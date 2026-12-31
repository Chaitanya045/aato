"""Pure-stdlib Aato harness tree specification, reader, writer, and validator.

Maps directly onto Aato's pure-JVM `HarnessProfile` (`files/harness/`) and
`MemoryStore` (`files/memory/skills/<slug>/SKILL.md`).
"""

from __future__ import annotations

import hashlib
import re
from dataclasses import dataclass
from pathlib import Path
from typing import Mapping


@dataclass(frozen=True)
class SurfaceSpec:
    name: str
    always_on: tuple[str, ...]
    always_on_max: int
    skill_dir: str = "skills"


AATO_SURFACE = SurfaceSpec(
    name="aato",
    always_on=(
        "systemprompt.md",
        "guardrails.md",
        "LongTermMEMORY.md",
        "tool_descriptions/tool_guidance.md",
    ),
    always_on_max=16_000,
    skill_dir="skills",
)

_FORBIDDEN_SUFFIXES = (".py", ".sh", ".bash", ".zsh", ".js", ".ts", ".mjs", ".cjs", ".rb", ".pl")
_FORBIDDEN_TOP_DIRS = frozenset({"agents", "subagents", "plugins", "hooks", "scripts"})


def fingerprint_tree(tree_map: Mapping[str, str]) -> str:
    """Returns a deterministic 16-hex-char SHA-256 fingerprint of a harness tree."""
    h = hashlib.sha256()
    for rel in sorted(tree_map):
        h.update(rel.encode("utf-8"))
        h.update(b"\x00")
        h.update(tree_map[rel].encode("utf-8"))
        h.update(b"\x00")
    return h.hexdigest()[:16]


def read_tree(surface: SurfaceSpec, root_dir: Path) -> dict[str, str]:
    """Reads all always-on files and skill markdown files from `root_dir`."""
    root = Path(root_dir).resolve()
    if not root.is_dir():
        return {}

    tree: dict[str, str] = {}
    for rel in surface.always_on:
        p = root / rel
        if p.is_file() and not p.is_symlink():
            tree[rel] = p.read_text(encoding="utf-8")

    skills_root = root / surface.skill_dir
    if skills_root.is_dir() and not skills_root.is_symlink():
        for p in sorted(skills_root.rglob("*")):
            if not p.is_file() or p.is_symlink():
                continue
            if "__pycache__" in p.parts:
                continue
            rel = p.relative_to(root).as_posix()
            tree[rel] = p.read_text(encoding="utf-8")

    # Also capture unexpected files (e.g. forbidden plugins/scripts) so validation catches them
    allowed_set = set(tree.keys())
    for p in sorted(root.rglob("*")):
        if not p.is_file() or p.is_symlink():
            continue
        if "__pycache__" in p.parts or p.name.startswith("."):
            continue
        rel = p.relative_to(root).as_posix()
        if rel not in allowed_set:
            try:
                tree[rel] = p.read_text(encoding="utf-8")
            except UnicodeDecodeError:
                tree[rel] = "<binary>"

    return tree


def write_tree(surface: SurfaceSpec, tree_map: Mapping[str, str], dst_dir: Path) -> None:
    """Writes a harness tree map safely into `dst_dir`, preventing path traversal."""
    root = Path(dst_dir).resolve()
    root.mkdir(parents=True, exist_ok=True)
    for rel, content in sorted(tree_map.items()):
        rel_path = Path(rel)
        if rel_path.is_absolute() or ".." in rel_path.parts:
            raise ValueError(f"Unsafe relative path in harness tree: {rel!r}")
        target = (root / rel_path).resolve()
        if root != target and root not in target.parents:
            raise ValueError(f"Path escapes destination root: {rel!r}")
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")


def validate_tree(surface: SurfaceSpec, tree_map: Mapping[str, str]) -> None:
    """Validates an Aato harness tree against surface layout and safety invariants."""
    problems: list[str] = []

    sys_prompt = tree_map.get("systemprompt.md", "").strip()
    guardrails = tree_map.get("guardrails.md", "")
    if not sys_prompt:
        problems.append("systemprompt.md must not be empty.")
    if "<untrusted_screen_data>" not in sys_prompt:
        problems.append("systemprompt.md must retain prompt-injection defense referencing <untrusted_screen_data>.")
    if "ask" not in sys_prompt or "done" not in sys_prompt:
        problems.append("systemprompt.md must document both `ask` and `done` tools.")

    always_on_set = set(surface.always_on)
    composed_len = sum(len(tree_map.get(rel, "")) for rel in surface.always_on)
    if composed_len > surface.always_on_max:
        problems.append(
            f"Always-on prompt files total {composed_len} chars, exceeding Aato's "
            f"{surface.always_on_max}-char cap."
        )

    skill_prefix = f"{surface.skill_dir}/"
    for rel, content in sorted(tree_map.items()):
        parts = Path(rel).parts
        if ".." in parts or rel.startswith("/"):
            problems.append(f"Unsafe path in harness tree: {rel}")
            continue
        if parts and parts[0] in _FORBIDDEN_TOP_DIRS:
            problems.append(f"Unsupported surface directory in Aato harness: {rel}")
            continue
        if rel.lower().endswith(_FORBIDDEN_SUFFIXES):
            problems.append(f"Executable scripts are forbidden in Aato harness: {rel}")
            continue
        if rel in always_on_set:
            continue
        if rel.startswith(skill_prefix):
            if rel == f"{skill_prefix}README.md":
                continue
            if len(parts) == 3 and parts[2] == "SKILL.md":
                slug = parts[1]
                has_name = bool(re.search(rf"^name:\s*{re.escape(slug)}\s*$", content, re.MULTILINE))
                has_desc = bool(re.search(r"^description:\s*\S+", content, re.MULTILINE))
                if not has_name:
                    problems.append(f"{rel} must declare YAML frontmatter `name: {slug}`.")
                if not has_desc:
                    problems.append(f"{rel} must declare YAML frontmatter `description: ...`.")
                if slug not in sys_prompt and slug not in guardrails:
                    problems.append(
                        f"Skill `{slug}` ({rel}) must be referenced by a trigger line in "
                        "systemprompt.md or guardrails.md."
                    )
            else:
                problems.append(f"Unexpected file under {skill_prefix}: {rel} (expected {skill_prefix}<slug>/SKILL.md).")
        else:
            problems.append(f"Unexpected file outside Aato surface: {rel}")

    if problems:
        raise ValueError("\n".join(problems))
