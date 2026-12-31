"""Pure-stdlib proposer abstractions for Aato's ECC Harness Optimizer.

Runs improver rounds via local CLI agents (`opencode run` or `claude -p`) with
isolated staging directories and automatic temp cleanup.
"""

from __future__ import annotations

import atexit
import shutil
import subprocess
import tempfile
import time
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class ChannelSpec:
    kind: str
    model: str
    effort: str = ""
    timeout: int = 300


@dataclass
class Reply:
    label: str
    text: str
    ok: bool = True
    wall_s: float = 0.0
    attempts: int = 1
    channel: str = ""
    error: str = ""
    audit: Path | None = None
    workspace: Path | None = None


class ProposerError(RuntimeError):
    def __init__(self, message: str, *, attempts: int = 1):
        super().__init__(message)
        self.attempts = attempts


class BaseProposer:
    """Minimal base interface for ECC harness proposers."""

    def __init__(self, spec: ChannelSpec, *, audit_dir: Path | None = None):
        self.spec = spec
        self.audit_dir = Path(audit_dir).resolve() if audit_dir else None
        self._calls: list[Reply] = []

    def call(self, mission: str, context_dir: Path, label: str, **kwargs) -> Reply:
        raise NotImplementedError


class OpenCodeCliProposer(BaseProposer):
    """Runs ECC improver rounds using the installed `opencode run` CLI directly."""

    def __init__(self, spec: ChannelSpec, *, audit_dir: Path | None = None, opencode_bin: str | None = None):
        super().__init__(spec=spec, audit_dir=audit_dir)
        self.opencode_bin = opencode_bin or shutil.which("opencode") or "opencode"
        self._temp_dirs: list[Path] = []
        atexit.register(self.cleanup)

    def cleanup(self) -> None:
        while self._temp_dirs:
            d = self._temp_dirs.pop()
            shutil.rmtree(d, ignore_errors=True)

    def call(self, mission: str, context_dir: Path, label: str, **kwargs) -> Reply:
        ctx = Path(context_dir).resolve()
        harvest = kwargs.get("harvest")
        staging_root = Path(tempfile.mkdtemp(prefix=f"ecc_aato_{label.replace('.', '_')}_"))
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
                audit_path: Path | None = self.audit_dir / f"{label}.txt"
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


class ClaudeCliProposer(BaseProposer):
    """Runs ECC improver rounds using the installed `claude` CLI directly."""

    def __init__(self, spec: ChannelSpec, *, audit_dir: Path | None = None, claude_bin: str | None = None):
        super().__init__(spec=spec, audit_dir=audit_dir)
        self.claude_bin = claude_bin or shutil.which("claude") or "claude"
        self._temp_dirs: list[Path] = []
        atexit.register(self.cleanup)

    def cleanup(self) -> None:
        while self._temp_dirs:
            d = self._temp_dirs.pop()
            shutil.rmtree(d, ignore_errors=True)

    def call(self, mission: str, context_dir: Path, label: str, **kwargs) -> Reply:
        ctx = Path(context_dir).resolve()
        harvest = kwargs.get("harvest")
        staging_root = Path(tempfile.mkdtemp(prefix=f"ecc_aato_{label.replace('.', '_')}_"))
        staged_ctx = staging_root / "context"
        shutil.copytree(ctx, staged_ctx)
        harvest_dir = (staging_root / harvest) if harvest else None

        cmd = [
            self.claude_bin,
            "-p",
            "--model",
            self.spec.model,
            "--permission-mode",
            "acceptEdits",
        ]
        t0 = time.time()
        try:
            proc = subprocess.run(
                cmd,
                input=str(mission),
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
                audit_path: Path | None = self.audit_dir / f"{label}.txt"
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
                    f"[{label}] claude_cli/{self.spec.model} failed (rc={proc.returncode}): {err_text or 'empty output'}",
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
                channel="claude_cli",
                error="",
                audit=audit_path,
                workspace=ws,
            )
        except ProposerError:
            raise
        except Exception as exc:
            shutil.rmtree(staging_root, ignore_errors=True)
            raise ProposerError(
                f"[{label}] claude_cli/{self.spec.model}: {type(exc).__name__}: {exc}",
                attempts=1,
            ) from exc
        self._calls.append(reply)
        return reply
