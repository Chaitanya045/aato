"""Pure-stdlib Aato Android substrate for pushing harness trees and rendering trajectories.

Maps Aato's editable configuration tree onto read-only `files/harness/` (loaded by
`HarnessProfile`) and `files/memory/skills/` (auto-loaded by `MemoryStore`).
"""

from __future__ import annotations

import json
import os
import shlex
import shutil
import subprocess
from pathlib import Path

from .tree import AATO_SURFACE, SurfaceSpec, fingerprint_tree, read_tree

AATO_PKG = "page.sharath.aato.dev"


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


def render_aato_trajectory(
    messages: list[dict],
    stream: list[dict] | None = None,
    *,
    obs_trunc: int = 50_000,
    max_chars: int = 120_000,
) -> str:
    """Renders Aato's `messages.json` (plus optional `stream.json`) into `[THOUGHT]/[ACTION]/[OBSERVATION]/[ERROR]` format."""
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
    """ADB substrate for pushing Aato harness trees and inspecting execution logs."""

    name: str = "aato"

    def __init__(self, *, serial: str = "emulator-5554", package: str = AATO_PKG):
        self.serial = serial
        self.package = package
        self.adb_bin = resolve_adb()

    def surface(self) -> SurfaceSpec:
        return AATO_SURFACE

    def push_to_device(self, harness_dir: Path | None) -> str:
        """Pushes an Aato harness tree into read-only `files/harness/` and `files/memory/skills/`."""
        self._adb("shell", "run-as", self.package, "rm", "-rf", "files/harness", "files/memory/skills", check=False)
        if harness_dir is None or not harness_dir.is_dir():
            return "default"
        tree_map = read_tree(AATO_SURFACE, harness_dir)
        for rel, content in sorted(tree_map.items()):
            dest = f"files/memory/{rel}" if rel.startswith("skills/") else f"files/harness/{rel}"
            parent = os.path.dirname(dest)
            inner = f"mkdir -p {shlex.quote(parent)} && cat > {shlex.quote(dest)}"
            self._adb(
                "shell",
                f"run-as {shlex.quote(self.package)} sh -c {shlex.quote(inner)}",
                input_bytes=content.encode("utf-8"),
            )
        return fingerprint_tree(tree_map)

    def read_trajectory(
        self,
        stream_path: Path,
        *,
        obs_trunc: int = 50_000,
        max_chars: int = 120_000,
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
