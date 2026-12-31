"""Pure-stdlib benchmark runner for Aato's Android torture suite (`TortureActivity`).

Supports two execution backends using the exact same ECC optimization pipeline:
- `emulator`: runs real `page.sharath.aato.dev` against `page.sharath.aato.harness/.TortureActivity`
  over `adb` using real LLMs (`opencode-go`, `openrouter`, `openai`, `anthropic`, `gemini`).
- `mock`: deterministic local Aato simulator for $0 CI verification and fast workflow checks.
"""

from __future__ import annotations

import json
import shlex
import threading
import time
from pathlib import Path

from .substrate import AATO_PKG, AatoSubstrate, render_aato_trajectory
from .tasks import AATO_TASKS, TASKS_BY_ID
from .tree import AATO_SURFACE, fingerprint_tree, read_tree, validate_tree as validate_surface_tree

HARNESS_PKG = "page.sharath.aato.harness"
BASE_HARNESS_DIR = Path(__file__).resolve().parent / "base_harness"


class AatoBenchmarkRunner:
    """Executes and grades Aato torture tasks on an Android emulator or deterministic mock."""

    def __init__(
        self,
        runs_root: Path,
        *,
        backend: str = "emulator",
        serial: str = "emulator-5554",
        provider: str = "opencode-go",
        model: str = "muse-ember-1.1",
        reasoning_effort: str = "low",
        api_key: str = "",
        task_ids: list[str] | None = None,
        timeout_s: int = 60,
        base_harness_dir: Path | None = None,
    ):
        self.runs_root = Path(runs_root).resolve()
        self.backend = backend
        self.serial = serial
        self.provider = provider
        self.model = model
        self.reasoning_effort = reasoning_effort.strip().lower() or "low"
        self.api_key = api_key
        self.timeout_s = timeout_s
        self._base_dir = (base_harness_dir or BASE_HARNESS_DIR).resolve()
        self._task_ids = list(task_ids) if task_ids else [t.task_id for t in AATO_TASKS]
        self.substrate = AatoSubstrate(serial=serial)
        self.execution_count = 0
        self._device_configured = False
        self._device_lock = threading.Lock()

    def tasks(self) -> list[str]:
        return list(self._task_ids)

    def domain_of(self, task_id: str) -> str:
        return TASKS_BY_ID[task_id].domain

    def task_prompt(self, task_id: str) -> str:
        return TASKS_BY_ID[task_id].prompt

    def base_harness(self) -> Path:
        return self._base_dir

    def validate_tree(self, tree: dict[str, str]) -> None:
        validate_surface_tree(AATO_SURFACE, tree)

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

    @staticmethod
    def _safe_json_loads(raw: str, default):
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
        with self._device_lock:
            if not self._device_configured:
                self._configure_device()
                self._device_configured = True

            effective_dir = harness_dir or self._base_dir
            harness_fp = self.substrate.push_to_device(effective_dir)
            chat_id = f"ecc_{task_id}_{int(time.time() * 1000)}"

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
        """Deterministic local simulation of Aato sensitivity to ECC harness edits."""
        effective_dir = harness_dir or self._base_dir
        tree_map = read_tree(AATO_SURFACE, effective_dir)
        combined_text = "\n".join(tree_map.values()).lower()
        harness_fp = fingerprint_tree(tree_map)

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


# Backwards-compatible alias for internal callers
AatoBenchmarkAdapter = AatoBenchmarkRunner
