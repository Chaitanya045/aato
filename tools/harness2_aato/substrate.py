"""Aato Substrate for Google Research Harness².

Maps Harness²'s `SurfaceSpec` directly onto Aato's pure-JVM `HarnessProfile` (`/memory/harness/`)
and `MemoryStore` (`/memory/skills/<name>/SKILL.md`), and renders Aato's `messages.json` /
`stream.json` traces into Harness²'s `[ACTION] / [OBSERVATION] / [ERROR]` grammar.
"""

from __future__ import annotations

import hashlib
import json
import os
import shlex
import shutil
import subprocess
from pathlib import Path
from typing import Mapping

from harness2.core import prompts as harness_prompts
from harness2.core import tree as harness_tree
from harness2.core.tree import SurfaceSpec
from harness2.substrate.base import Install

AATO_PKG = "page.sharath.aato.dev"

_AATO_SURFACE_MD = """\
# WHAT YOU CAN CHANGE

Aato's editable Android agent configuration lives in a compact tree loaded directly by `HarnessProfile` and `MemoryStore`:

| path | what it is | when it is in context |
|---|---|---|
| `systemprompt.md` | core role, operating principles, CLI reference | ALWAYS ON (static `messages[0]`, KV-cached across steps) |
| `guardrails.md` | concise standing reliability and efficiency rules | ALWAYS ON (appended to `messages[0]`) |
| `tool_descriptions/tool_guidance.md` | CLI chaining and fallback rules for `phone`/`data` | ALWAYS ON (appended to `messages[0]`) |
| `LongTermMEMORY.md` | durable Android UI automation facts | Turn-1 context (once per session) |
| `skills/<slug>/SKILL.md` | app or UI-domain playbook | Auto-loaded ON DEMAND by `MemoryStore.findMatchingSkill` when app/package matches |

Rules that decide whether a proposal survives static validation:
- Always-on files (`systemprompt.md`, `guardrails.md`, `LongTermMEMORY.md`, `tool_descriptions/tool_guidance.md`) must stay under 16,000 chars total.
- `systemprompt.md` must preserve prompt-injection defense referencing `<untrusted_screen_data>` and document both `ask` and `done`.
- `skills/<slug>/SKILL.md` must include YAML frontmatter with `name: <slug>` matching the directory and `description:`, and be named in `guardrails.md` or `systemprompt.md`.
- Do NOT create subagents, plugins, or Python scripts (Aato runs as a single on-device Kotlin loop).

# HOW TO MAKE A CHANGE

The harness is in `context/harness/`, and it is YOURS TO EDIT. Open the files, change them in
place with your normal tools, and create new skills where a domain playbook is the right lever.
Your edits on disk ARE the proposal.

- Files you do not touch are inherited unchanged.
- If the evidence does not argue for any change, leave everything as it is and say KEEP_BASE in your notes.

Then reply with ONE `<notes>` block explaining the trajectory moment that motivated each edit."""


def register_aato_prompt_surface() -> None:
    """Registers the `aato` surface text in `harness2.core.prompts` once."""
    if "aato" in harness_prompts._SURFACE_TEXTS:
        return
    oc = harness_prompts._SURFACE_TEXTS["opencode"]
    harness_prompts._SURFACE_TEXTS["aato"] = harness_prompts._SurfaceText(
        surface_md=_AATO_SURFACE_MD,
        inv=oc.inv.replace("`plugin/<name>.ts` hook", "`guardrails.md` rule"),
        dom=oc.dom,
        tts_surface=_AATO_SURFACE_MD,
    )


register_aato_prompt_surface()

AATO_SURFACE = SurfaceSpec(
    name="aato",
    always_on=(
        "systemprompt.md",
        "guardrails.md",
        "LongTermMEMORY.md",
        "tool_descriptions/tool_guidance.md",
    ),
    always_on_max=16_000,
    always_on_cap_reason=(
        "HarnessProfile.MAX_COMPOSED_PROMPT_CHARS caps Aato's static system prompt at 16,000 chars "
        "to protect mobile token latency and provider KV prompt caching"
    ),
    skill_dir="skills",
    skill_name_rule="must_match",
    trigger_hint=(
        'Fix it by adding a trigger line naming `{name}` to systemprompt.md or guardrails.md, '
        'e.g. "When <the Android app/screen>, load the `{name}` skill."'
    ),
    autotrigger_file="guardrails.md",
    trigger_line="- When {desc}, load the `{name}` skill.\n",
    subagent_requires_mode=False,
    plugin_dir=None,
    hooks_file=None,
    hook_events=frozenset(),
    compile_skill_scripts=False,
    reject_empty_always_on=False,
    stubs=(
        (
            "skills/README.md",
            "<!-- c6: reusable Android app playbooks auto-loaded by MemoryStore.findMatchingSkill. "
            "Add one as skills/<slug>/SKILL.md with frontmatter `name:` matching <slug> and `description:`. -->\n",
        ),
    ),
)


def resolve_adb() -> str:
    found = shutil.which("adb")
    if found:
        return found
    for env_var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(env_var)
        if root:
            cand = os.path.join(root, "platform-tools", "adb")
            if os.path.isfile(cand):
                return cand
    home_cand = os.path.expanduser("~/Android/Sdk/platform-tools/adb")
    if os.path.isfile(home_cand):
        return home_cand
    return "adb"


def fingerprint_tree(tree_map: Mapping[str, str]) -> str:
    h = hashlib.sha256()
    for rel in sorted(tree_map):
        h.update(rel.encode("utf-8"))
        h.update(b"\x00")
        h.update(tree_map[rel].encode("utf-8"))
        h.update(b"\x00")
    return h.hexdigest()[:16]


def render_aato_trajectory(
    messages: list[dict],
    stream: list[dict] | None = None,
    *,
    obs_trunc: int = 50_000,
    max_chars: int = 120_000,
) -> str:
    """Renders Aato's `messages.json` (plus optional `stream.json`) into Harness² grammar."""
    lines: list[str] = []
    for msg in messages:
        role = str(msg.get("role", ""))
        if role == "system":
            continue
        if role == "assistant":
            text = msg.get("content")
            if isinstance(text, str) and text.strip():
                lines.append(f"[THOUGHT]\n{text.strip()[:2000]}")
            tool_calls = msg.get("tool_calls") or []
            for tc in tool_calls:
                fn = tc.get("function") or {}
                name = fn.get("name", "unknown")
                raw_args = fn.get("arguments", "{}")
                lines.append(f"[ACTION] {name}({str(raw_args)[:2000]})")
        elif role == "tool":
            content = str(msg.get("content", "")).strip()
            clipped = content[:obs_trunc]
            if clipped.startswith("ERROR:") or clipped.startswith("exit=1") or clipped.startswith("exit=2"):
                lines.append(f"[ERROR]\n{clipped}")
            else:
                lines.append(f"[OBSERVATION]\n{clipped}")

    if not lines and stream:
        for entry in stream:
            kind = entry.get("kind", "")
            title = str(entry.get("title", "")).strip()
            body = str(entry.get("body", "")).strip()
            meta = str(entry.get("meta", "")).strip()
            if kind == "WHISPER":
                lines.append(f"[ACTION] {title}: {body}")
                if meta:
                    lines.append(f"[OBSERVATION]\n{meta[:obs_trunc]}")
            elif kind == "ERROR":
                lines.append(f"[ERROR]\n{title}: {body}")
            elif kind in ("DONE", "ASK", "NOTIFY"):
                lines.append(f"[OBSERVATION]\n[{kind}] {title}: {body[:obs_trunc]}")

    rendered = "\n\n".join(lines).strip()
    if len(rendered) > max_chars:
        rendered = rendered[:max_chars] + "\n...[truncated]"
    return rendered or "[OBSERVATION]\n(empty trajectory)"


class AatoSubstrate:
    """Harness² Substrate for Aato (`HarnessProfile` + `MemoryStore` skills)."""

    name: str = "aato"

    def __init__(self, *, serial: str = "emulator-5554", package: str = AATO_PKG):
        self.serial = serial
        self.package = package
        self.adb_bin = resolve_adb()

    def surface(self) -> SurfaceSpec:
        return AATO_SURFACE

    def materialise(
        self,
        tree_dir: Path,
        spec=None,
        ctx: Mapping[str, str] | None = None,
    ) -> Install:
        tree_map = harness_tree.read_tree(AATO_SURFACE, tree_dir)
        fp = fingerprint_tree(tree_map)
        staging = Path(tree_dir).resolve()
        return Install(staging_dir=staging, fingerprint=fp, extras={"package": self.package})

    def push_to_device(self, harness_dir: Path | None) -> str:
        """Pushes an Aato harness tree into read-only `files/harness/` and `files/memory/skills/`."""
        self._adb("shell", "run-as", self.package, "rm", "-rf", "files/harness", "files/memory/skills", check=False)
        if harness_dir is None or not harness_dir.is_dir():
            return "default"
        tree_map = harness_tree.read_tree(AATO_SURFACE, harness_dir)
        for rel, content in sorted(tree_map.items()):
            dest = f"files/memory/{rel}" if rel.startswith("skills/") else f"files/harness/{rel}"
            parent = os.path.dirname(dest)
            self._adb(
                "shell",
                "run-as",
                self.package,
                "sh",
                "-c",
                'mkdir -p "$1" && cat > "$2"',
                "_",
                parent,
                dest,
                input_bytes=content.encode("utf-8"),
            )
        return fingerprint_tree(tree_map)

    def read_trajectory(
        self,
        stream_path: Path,
        *,
        obs_trunc: int = 50_000,
        max_chars: int = 120_000,
        args_trunc: int = 2000,
    ) -> str:
        run_dir = stream_path.parent
        msgs_path = run_dir / "messages.json"
        messages = json.loads(msgs_path.read_text(encoding="utf-8")) if msgs_path.is_file() else []
        stream = json.loads(stream_path.read_text(encoding="utf-8")) if stream_path.is_file() else []
        return render_aato_trajectory(messages, stream, obs_trunc=obs_trunc, max_chars=max_chars)

    def preflight(self) -> None:
        res = subprocess.run([self.adb_bin, "devices"], capture_output=True, text=True)
        if res.returncode != 0 or self.serial not in res.stdout:
            raise RuntimeError(
                f"Android device/emulator {self.serial!r} not connected via {self.adb_bin}. "
                "Start the bone-api36 emulator or pass --mock for offline testing."
            )

    def _adb(self, *args: str, check: bool = True, input_bytes: bytes | None = None) -> str:
        res = subprocess.run([self.adb_bin, "-s", self.serial, *args], input=input_bytes, capture_output=True)
        if check and res.returncode != 0:
            raise RuntimeError(f"adb {' '.join(args)} failed: {res.stderr.decode(errors='replace')}")
        return res.stdout.decode(errors="replace")
