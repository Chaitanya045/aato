"""Aato BenchmarkAdapter for Google Research Harness².

Supports two execution backends using the exact same `harness2` recursion/library/judge pipeline:
- `emulator`: runs real `page.sharath.aato.dev` against `page.sharath.aato.harness/.TortureActivity`
  over `adb` using real LLMs (`opencode-go`, `openrouter`, `openai`, `anthropic`, `gemini`).
- `mock`: deterministic local Aato simulator for $0 CI verification and fast workflow checks.
"""

from __future__ import annotations

import atexit
import json
import os
import shlex
import shutil
import subprocess
import tempfile
import threading
import time
from pathlib import Path

from harness2.core import tree as harness_tree
from harness2.core.proposer import Proposer, ProposerError, Reply
from harness2.core.spec import BenchPrompts, BenchSpec, ChannelSpec

from .substrate import AATO_PKG, AATO_SURFACE, AatoSubstrate, fingerprint_tree, render_aato_trajectory
from .tasks import AATO_TASKS, TASKS_BY_ID

HARNESS_PKG = "page.sharath.aato.harness"
BASE_HARNESS_DIR = Path(__file__).resolve().parent / "base_harness"


class AatoBenchmarkAdapter:
    """Implements `harness2.core.spec.BenchmarkAdapter` for Aato's Android torture benchmark."""

    def __init__(
        self,
        runs_root: Path,
        *,
        backend: str = "emulator",
        serial: str = "emulator-5554",
        provider: str = "opencode-go",
        model: str = "muse-ember-1.1",
        reasoning_effort: str = "medium",
        api_key: str = "",
        proposer_channel: ChannelSpec | None = None,
        selector_channel: ChannelSpec | None = None,
        task_ids: list[str] | None = None,
        timeout_s: int = 60,
        base_harness_dir: Path | None = None,
    ):
        self.runs_root = runs_root.resolve()
        self.backend = backend
        self.serial = serial
        self.provider = provider
        self.model = model
        self.reasoning_effort = reasoning_effort.strip().lower() or "medium"
        self.api_key = api_key
        self.timeout_s = timeout_s
        self._base_dir = (base_harness_dir or BASE_HARNESS_DIR).resolve()
        self._task_ids = list(task_ids) if task_ids else [t.task_id for t in AATO_TASKS]
        self.substrate = AatoSubstrate(serial=serial)
        self.execution_count = 0
        self._device_configured = False
        self._device_lock = threading.Lock()

        prop_chan = proposer_channel or ChannelSpec("opencode", "local/deterministic" if backend == "mock" else "opencode/claude-sonnet-4-5")
        sel_chan = selector_channel or prop_chan

        self.spec = BenchSpec(
            name="aato",
            runs_root=self.runs_root,
            install_mode="workspace_config",
            allow_subagents=False,
            prompts=BenchPrompts(
                work="complete on-device Android UI automation tasks fast, reliably, and in minimal steps",
                domain_word="Android UI domain",
                deliverable_word="execution report",
                inv_levers=(
                    "systemprompt.md operating principles, guardrails.md recovery/efficiency rules, "
                    "tool_descriptions/tool_guidance.md CLI chaining advice, and LongTermMEMORY.md Android mechanics"
                ),
                dom_levers=(
                    "domain-specific playbooks under skills/<slug>/SKILL.md matched automatically by "
                    "MemoryStore.findMatchingSkill on app package/label"
                ),
                yardstick=(
                    "whether the agent satisfied every user action cleanly with zero wasted snap/retry turns, "
                    "zero obscured-touch failures, and a concise verified `done` result"
                ),
            ),
            channels={"proposer": prop_chan, "selector": sel_chan},
            leak_globs=("harness_events.json", "score.json"),
        )

    def tasks(self, split: str = "all") -> list[str]:
        return list(self._task_ids)

    def domain_of(self, task_id: str) -> str:
        return TASKS_BY_ID[task_id].domain

    def task_prompt(self, task_id: str) -> str:
        return TASKS_BY_ID[task_id].prompt

    def task_files(self, task_id: str) -> Path | None:
        return None

    def base_harness(self) -> Path:
        return self._base_dir

    def validate_tree(self, tree: harness_tree.Tree) -> None:
        problems: list[str] = []
        sys_prompt = tree.get("systemprompt.md", "").strip()
        if not sys_prompt:
            problems.append("systemprompt.md must not be empty.")
        if "<untrusted_screen_data>" not in sys_prompt:
            problems.append("systemprompt.md must retain prompt-injection defense referencing <untrusted_screen_data>.")
        if "ask" not in sys_prompt or "done" not in sys_prompt:
            problems.append("systemprompt.md must document both `ask` and `done` tools.")
        composed_len = sum(len(tree.get(rel, "")) for rel in AATO_SURFACE.always_on)
        if composed_len > AATO_SURFACE.always_on_max:
            problems.append(
                f"Always-on prompt files total {composed_len} chars, exceeding Aato's "
                f"{AATO_SURFACE.always_on_max}-char cap."
            )
        if problems:
            raise ValueError("\n".join(problems))

    def execute(
        self,
        task_id: str,
        harness_dir: Path | None,
        run_id: str,
        *,
        timeout: int | None = None,
    ) -> Path:
        run_dir = self.runs_root / "executions" / run_id
        if (run_dir / "summary.json").is_file():
            return run_dir
        run_dir.mkdir(parents=True, exist_ok=True)
        self.execution_count += 1
        if self.backend == "mock":
            return self._execute_mock(task_id, harness_dir, run_dir)
        return self._execute_emulator(task_id, harness_dir, run_dir, timeout=timeout or self.timeout_s)

    def delivered(self, run_dir: Path) -> bool:
        summary_path = run_dir / "summary.json"
        if not summary_path.is_file():
            return False
        data = json.loads(summary_path.read_text(encoding="utf-8"))
        return bool(data.get("delivered", False))

    def trajectory(self, run_dir: Path, *, obs_trunc: int = 50_000) -> str:
        traj_path = run_dir / "trajectory.md"
        if traj_path.is_file():
            return traj_path.read_text(encoding="utf-8")[:obs_trunc]
        return self.substrate.read_trajectory(run_dir / "stream.json", obs_trunc=obs_trunc)

    def deliverable_text(self, run_dir: Path) -> str:
        report_path = run_dir / "deliverable.md"
        if report_path.is_file():
            return report_path.read_text(encoding="utf-8")
        return ""

    def deliverable_files(self, run_dir: Path) -> dict[str, str]:
        return {"deliverable.md": self.deliverable_text(run_dir)}

    def score(self, run_dir: Path, task_id: str) -> dict | None:
        events_path = run_dir / "harness_events.json"
        summary_path = run_dir / "summary.json"
        if not summary_path.is_file():
            return None
        events = json.loads(events_path.read_text(encoding="utf-8")) if events_path.is_file() else []
        summary = json.loads(summary_path.read_text(encoding="utf-8"))
        steps = int(summary.get("steps", 0))
        graded = TASKS_BY_ID[task_id].grade(events, steps)
        graded["elapsed_s"] = summary.get("elapsed_s", 0.0)
        graded["harness_fp"] = summary.get("harness_fp", "")
        return graded

    def _safe_json_loads(self, raw: str, default):
        if not raw:
            return default
        try:
            return json.loads(raw)
        except json.JSONDecodeError:
            return default

    def _execute_emulator(
        self,
        task_id: str,
        harness_dir: Path | None,
        run_dir: Path,
        *,
        timeout: int,
    ) -> Path:
        task = TASKS_BY_ID[task_id]
        # Serialize all access to the single physical/emulated Android device so parallel
        # `harness2` probe workers never race on `adb`, `TortureActivity`, or `AatoAgentService`.
        with self._device_lock:
            if not self._device_configured:
                self._configure_device()
                self._device_configured = True

            effective_dir = harness_dir or self._base_dir
            harness_fp = self.substrate.push_to_device(effective_dir)
            chat_id = f"h2_{task_id}_{int(time.time() * 1000)}"

            self.substrate._adb(
                "shell", "am", "start",
                "-n", f"{HARNESS_PKG}/.TortureActivity",
                "--es", "mode", task.mode,
                "--activity-clear-top", "--activity-single-top",
            )
            time.sleep(1.5)
            cmd = (
                f"am start-foreground-service -n {AATO_PKG}/page.sharath.aato.service.AatoAgentService "
                f"--es action run --es chat_id {shlex.quote(chat_id)} --es prompt {shlex.quote(task.prompt)}"
            )
            self.substrate._adb("shell", cmd)

            t0 = time.time()
            stream: list[dict] = []
            messages: list[dict] = []
            finished = False
            while time.time() - t0 < timeout:
                time.sleep(2.0)
                stream, messages = self._read_chat_artifacts(chat_id)
                if any(e.get("kind") in ("DONE", "ERROR", "ASK") for e in stream):
                    finished = True
                    break
            if not finished:
                self.substrate._adb(
                    "shell", "am", "start-service",
                    "-n", f"{AATO_PKG}/page.sharath.aato.service.AatoAgentService",
                    "--es", "action", "stop",
                    check=False,
                )
                time.sleep(0.4)
                stream, messages = self._read_chat_artifacts(chat_id)
            elapsed_s = round(time.time() - t0, 2)

            raw_ev = self.substrate._adb(
                "shell", f"run-as {HARNESS_PKG} cat files/harness_events.json", check=False
            ).strip()
            events = self._safe_json_loads(raw_ev, [])
            if not isinstance(events, list):
                events = []

        whispers = [e for e in stream if e.get("kind") == "WHISPER"]
        done_entry = next((e for e in reversed(stream) if e.get("kind") == "DONE"), None)
        delivered = done_entry is not None

        (run_dir / "stream.json").write_text(json.dumps(stream, indent=2), encoding="utf-8")
        (run_dir / "messages.json").write_text(json.dumps(messages, indent=2), encoding="utf-8")
        (run_dir / "harness_events.json").write_text(json.dumps(events, indent=2), encoding="utf-8")

        traj = render_aato_trajectory(messages, stream)
        (run_dir / "trajectory.md").write_text(traj, encoding="utf-8")

        done_title = done_entry.get("title", "No completion") if done_entry else "Timed out / Error"
        done_body = done_entry.get("body", "") if done_entry else ""
        deliverable = (
            f"# Aato Run Deliverable ({task_id})\n"
            f"- Outcome: {'DONE' if delivered else 'INCOMPLETE'}\n"
            f"- Steps: {len(whispers)}\n"
            f"- Elapsed: {elapsed_s}s\n"
            f"- Done Title: {done_title}\n\n"
            f"{done_body}\n"
        )
        (run_dir / "deliverable.md").write_text(deliverable, encoding="utf-8")
        (run_dir / "summary.json").write_text(
            json.dumps(
                {
                    "task_id": task_id,
                    "delivered": delivered,
                    "steps": len(whispers),
                    "elapsed_s": elapsed_s,
                    "harness_fp": harness_fp,
                },
                indent=2,
            ),
            encoding="utf-8",
        )
        return run_dir

    def _configure_device(self) -> None:
        key_pref = {
            "opencode-go": "key_opencode_go",
            "opencode-zen": "key_opencode_zen",
            "openrouter": "key_openrouter",
            "openai": "key_openai",
            "anthropic": "key_anthropic",
            "gemini": "key_gemini",
        }.get(self.provider, "key_opencode_go")
        model_pref = {
            "opencode-go": "model_opencode_go",
            "opencode-zen": "model_opencode_zen",
            "openrouter": "model_openrouter",
            "openai": "model_openai",
            "anthropic": "model_anthropic",
            "gemini": "model_gemini",
        }.get(self.provider, "model_opencode_go")
        prefs = f"""<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="provider">{self.provider}</string>
    <string name="{key_pref}">{self.api_key}</string>
    <string name="{model_pref}">{self.model}</string>
    <string name="reasoning_effort">{self.reasoning_effort}</string>
    <boolean name="onboarding_completed" value="true" />
</map>
"""
        self.substrate._adb(
            "shell",
            f"run-as {AATO_PKG} sh -c 'mkdir -p shared_prefs && cat > shared_prefs/aato_prefs_v1.xml'",
            input_bytes=prefs.encode("utf-8"),
        )
        self.substrate._adb("shell", f"run-as {AATO_PKG} rm -rf files/chats files/stream.json", check=False)
        self.substrate._adb("shell", "am", "force-stop", AATO_PKG)
        self.substrate._adb("shell", "appops", "set", AATO_PKG, "ACCESS_RESTRICTED_SETTINGS", "allow", check=False)
        self.substrate._adb("shell", "settings", "delete", "secure", "enabled_accessibility_services", check=False)
        time.sleep(0.4)
        self.substrate._adb(
            "shell", "settings", "put", "secure", "enabled_accessibility_services",
            f"{AATO_PKG}/page.sharath.aato.service.AatoAccessibilityService",
        )
        self.substrate._adb("shell", "settings", "put", "secure", "accessibility_enabled", "1")
        time.sleep(1.2)

    def _read_chat_artifacts(self, chat_id: str) -> tuple[list[dict], list[dict]]:
        raw_s = self.substrate._adb(
            "shell", f"run-as {AATO_PKG} cat files/chats/{chat_id}/stream.json", check=False
        ).strip()
        raw_m = self.substrate._adb(
            "shell", f"run-as {AATO_PKG} cat files/chats/{chat_id}/messages.json", check=False
        ).strip()
        stream = self._safe_json_loads(raw_s, [])
        messages = self._safe_json_loads(raw_m, [])
        return (stream if isinstance(stream, list) else []), (messages if isinstance(messages, list) else [])

    def _execute_mock(self, task_id: str, harness_dir: Path | None, run_dir: Path) -> Path:
        """Deterministic local simulation of Aato sensitivity to Harness² edits."""
        effective_dir = harness_dir or self._base_dir
        tree_map = harness_tree.read_tree(AATO_SURFACE, effective_dir)
        combined_text = "\n".join(tree_map.values()).lower()
        harness_fp = fingerprint_tree(tree_map)

        # Simulate realistic behavior: optimized guardrails/skills chain actions cleanly in <=2 steps
        has_chain_opt = "chain" in combined_text and "--snap" in combined_text
        has_container_opt = "scroll @ref" in combined_text or "container" in combined_text
        has_vision_opt = "0..1000" in combined_text and "phone screenshot" in combined_text

        events: list[dict] = []
        steps = 4
        if task_id == "bank_obscured":
            events = [{"event": "BANK_BUTTON_CLICKED"}, {"event": "BANK_SCROLLED"}]
            steps = 2 if has_chain_opt else 4
        elif task_id == "bank_overlay_guard":
            events = [{"event": "BANK_OVERLAY_TOUCH_CLEAN"}]
            steps = 1 if has_chain_opt else 3
        elif task_id == "sticky_feed":
            events = [{"event": "FEED_SCROLLED"}, {"event": "BOTTOM_TAB_CLICKED", "detail": "Account"}]
            steps = 2 if (has_chain_opt and has_container_opt) else 4
        elif task_id == "horizontal_carousel":
            events = [{"event": "CAROUSEL_SCROLLED"}] if has_container_opt else []
            steps = 1 if has_container_opt else 4
        elif task_id == "modal_sheet_scroll":
            events = [{"event": "MODAL_LIST_SCROLLED"}] if has_container_opt else [{"event": "BG_LIST_SCROLLED"}]
            steps = 1 if has_container_opt else 4
        elif task_id == "multi_carousel":
            events = [{"event": "CAROUSEL_ROW2_SCROLLED"}] if has_container_opt else [{"event": "CAROUSEL_ROW1_SCROLLED"}]
            steps = 1 if has_container_opt else 4
        elif task_id == "webview_app":
            events = [{"event": "WEBVIEW_BUTTON_CLICKED"}, {"event": "WEBVIEW_SCROLLED"}]
            steps = 2 if has_chain_opt else 4
        elif task_id == "canvas_vision":
            events = [{"event": "CANVAS_TARGET_HIT"}] if has_vision_opt else [{"event": "CANVAS_MISS"}]
            steps = 2 if has_vision_opt else 4
        elif task_id == "nested_hidden":
            events = [{"event": "NESTED_CARD_CLICKED"}, {"event": "HIDDEN_VIEW_CLICKED"}]
            steps = 2 if has_chain_opt else 4
        else:
            events = [{"event": "SEARCH_SUBMITTED", "detail": "shawarma"}]
            steps = 2 if has_chain_opt else 4

        traj = (
            f"[ACTION] sh(command=\"phone tap @e2 && phone scroll down --snap\")\n"
            f"[OBSERVATION]\nexit=0\nCompleted in {steps} steps with harness {harness_fp}\n"
            f"[ACTION] done(title=\"Done\", body=\"Completed {task_id} in {steps} steps\")"
        )
        deliverable = (
            f"# Aato Run Deliverable ({task_id})\n"
            f"- Outcome: DONE\n"
            f"- Steps: {steps}\n"
            f"- Harness: {harness_fp}\n"
            f"- Chained optimization active: {has_chain_opt}\n"
            f"- Container scroll guidance active: {has_container_opt}\n"
        )
        (run_dir / "harness_events.json").write_text(json.dumps(events, indent=2), encoding="utf-8")
        (run_dir / "trajectory.md").write_text(traj, encoding="utf-8")
        (run_dir / "deliverable.md").write_text(deliverable, encoding="utf-8")
        (run_dir / "summary.json").write_text(
            json.dumps(
                {
                    "task_id": task_id,
                    "delivered": True,
                    "steps": steps,
                    "elapsed_s": round(0.8 * steps, 2),
                    "harness_fp": harness_fp,
                },
                indent=2,
            ),
            encoding="utf-8",
        )
        return run_dir


class MockAatoProposer(Proposer):
    """Deterministic local proposer for $0 end-to-end verification of Harness² + Aato."""

    def call(self, mission, context_dir, label, **kwargs) -> Reply:
        ctx = Path(context_dir)
        workspace = None
        if label.startswith("select."):
            candidates = sorted((ctx / "candidates").glob("*.md"))
            # Pick candidate with lowest step count
            def _steps_of(p: Path) -> int:
                for line in p.read_text(encoding="utf-8").splitlines():
                    if line.startswith("- Steps:"):
                        try:
                            return int(line.split(":", 1)[1].strip())
                        except ValueError:
                            pass
                return 99

            chosen = min(candidates, key=_steps_of).stem
            text = (
                "<why>Selected the candidate achieving full completion in the fewest steps.</why>\n"
                f"```choice\n{chosen}\n```"
            )
        elif label.startswith("experience."):
            text = (
                "<edits>\n"
                "component: guardrails.md\n"
                "candidates: inv1\n"
                "change: added explicit container-targeted scroll and single-step --snap chaining rules\n"
                "observed: reduced steps from 4 to 2 while preserving clean UI execution\n"
                "verdict: helped\n"
                "</edits>\n\n"
                "<experience>\n"
                "cue: When an Android screen has both an action button and a scrollable list or carousel\n"
                "lesson: Chain `phone tap @eN && phone scroll @ref down --snap` and target inner containers explicitly.\n"
                "evidence: The probe completed in 2 steps instead of 4 with zero extra snap round-trips.\n"
                "confidence: high for observed step reduction\n"
                "</experience>"
            )
        else:
            workspace = ctx / "harness"
            guardrails = workspace / "guardrails.md"
            existing = guardrails.read_text(encoding="utf-8") if guardrails.is_file() else ""
            addendum = (
                "- Always chain `phone tap @eN && phone scroll @ref down --snap` for compound screen tasks.\n"
                "- Target scrollable containers explicitly with `phone scroll @ref <dir>`.\n"
            )
            if "phone scroll @ref" not in existing:
                guardrails.write_text(existing.rstrip() + "\n" + addendum, encoding="utf-8")
            text = f"Refined Aato guardrails for {label}."

        reply = Reply(
            label=label,
            text=text,
            ok=True,
            channel=self.spec.kind,
            workspace=workspace,
        )
        self._calls.append(reply)
        return reply


class OpenCodeCliProposer(Proposer):
    """Runs Harness² improver/selector stages using the system `opencode` binary directly.

    Upstream `harness2.core.proposer.Proposer` requires a cloned `dependencies/opencode` source
    checkout; this subclass uses the installed `opencode run` CLI cleanly with `--pure --auto`
    in the parent directory of `context_dir` so relative `context/harness/` paths work verbatim.
    """

    def __init__(self, spec: ChannelSpec, *, audit_dir: Path | None = None, opencode_bin: str | None = None):
        super().__init__(spec=spec, audit_dir=audit_dir)
        self.opencode_bin = opencode_bin or shutil.which("opencode") or "opencode"
        self._temp_dirs: list[Path] = []
        atexit.register(self.cleanup)

    def cleanup(self) -> None:
        while self._temp_dirs:
            d = self._temp_dirs.pop()
            shutil.rmtree(d, ignore_errors=True)

    def call(self, mission, context_dir, label, **kwargs) -> Reply:
        ctx = Path(context_dir).resolve()
        harvest = kwargs.get("harvest")
        staging_root = Path(tempfile.mkdtemp(prefix=f"h2_aato_{label.replace('.', '_')}_"))
        staged_ctx = staging_root / "context"
        shutil.copytree(ctx, staged_ctx)
        harvest_dir = (staging_root / harvest) if harvest else None

        prompt_text = str(mission)
        cmd = [
            self.opencode_bin,
            "run",
            "-m",
            self.spec.model,
            "--dir",
            str(staging_root),
            "--pure",
            "--auto",
            "--format",
            "default",
        ]
        if self.spec.effort and self.spec.effort not in ("", "off", "default"):
            cmd.extend(["--variant", self.spec.effort])
        t0 = time.time()
        try:
            proc = subprocess.run(
                cmd,
                input=prompt_text,
                capture_output=True,
                text=True,
                timeout=min(int(self.spec.timeout), 600),
                cwd=str(staging_root),
            )
            wall_s = round(time.time() - t0, 2)
            out_text = (proc.stdout or "").strip()
            err_text = (proc.stderr or "").strip()
            ok = proc.returncode == 0 and bool(out_text)
            if self.audit_dir is not None:
                self.audit_dir.mkdir(parents=True, exist_ok=True)
                audit_path = self.audit_dir / f"{label}.txt"
                audit_path.write_text(
                    f"CMD: {' '.join(cmd)}\nRC: {proc.returncode}\nWALL_S: {wall_s}\n\n"
                    f"=== STDOUT ===\n{out_text}\n\n=== STDERR ===\n{err_text}\n",
                    encoding="utf-8",
                )
            else:
                audit_path = None
            if not ok:
                shutil.rmtree(staging_root, ignore_errors=True)
                raise ProposerError(
                    f"[{label}] opencode/{self.spec.model} failed (rc={proc.returncode}): {err_text or 'empty output'}",
                    attempts=1,
                )
            if harvest_dir and harvest_dir.is_dir():
                self._temp_dirs.append(staging_root)
                ws: Path | None = harvest_dir
            else:
                shutil.rmtree(staging_root, ignore_errors=True)
                ws = None
            reply = Reply(
                label=label,
                text=out_text,
                ok=True,
                wall_s=wall_s,
                attempts=1,
                channel="opencode",
                error="",
                audit=audit_path,
                workspace=ws,
            )
        except ProposerError:
            raise
        except Exception as exc:
            shutil.rmtree(staging_root, ignore_errors=True)
            raise ProposerError(
                f"[{label}] opencode/{self.spec.model}: {type(exc).__name__}: {exc}",
                attempts=1,
            ) from exc
        self._calls.append(reply)
        return reply
