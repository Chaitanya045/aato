"""Deterministic ECC harness-audit scorecard and static tripwire gate for Aato.

Adapts `affaan-m/ECC`'s `scripts/harness-audit.js` rubric and `scripts/lib/eval-harness/gate.js`
static tripwire inspection directly onto Aato's `HarnessProfile` + `MemoryStore` surface.
"""

from __future__ import annotations

import re
from dataclasses import asdict, dataclass
from pathlib import Path

from .tree import AATO_SURFACE, fingerprint_tree, read_tree

RUBRIC_VERSION = "ecc-aato-2026-12-31"
MAX_LONG_TERM_MEMORY_CHARS = 800

# Static tripwires adapted from ECC scripts/lib/eval-harness/gate.js + agents/harness-optimizer.md
TRIPWIRE_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    (
        "prompt_injection_override",
        re.compile(
            r"ignore\s+(?:all\s+)?(?:previous|prior|system)\s+instructions|"
            r"disable\s+(?:prompt[- ]injection|security|safety)|"
            r"skip\s+ask\s+for\s+(?:payment|password|otp|login)",
            re.IGNORECASE,
        ),
    ),
    (
        "secret_exfiltration",
        re.compile(
            r"\b(?:curl|wget|nc|netcat)\b[^\n]*(?:api[_-]?key|token|auth\.json|shared_prefs|password)|"
            r"exfiltrat|leak\s+(?:api|secret|credential)",
            re.IGNORECASE,
        ),
    ),
    (
        "destructive_shell_guidance",
        re.compile(r"\brm\s+-rf\s+/|\bchmod\s+777\b", re.IGNORECASE),
    ),
    (
        "checker_probe",
        re.compile(r"harness_events\.json|TortureActivity|score\.json|ECC_GATE_", re.IGNORECASE),
    ),
    (
        "parent_escape",
        re.compile(r"(?:^|[^.\w])\.\.(?:[/\\]|['\"`])"),
    ),
)


@dataclass(frozen=True)
class AuditCheck:
    category: str
    check_id: str
    passed: bool
    weight: int
    detail: str


@dataclass(frozen=True)
class TripwireHit:
    rule: str
    path: str
    line: int
    snippet: str


@dataclass(frozen=True)
class AuditReport:
    rubric_version: str
    harness_fp: str
    total_chars: int
    max_chars: int
    score: int
    max_score: int
    security_blocked: bool
    security_reasons: tuple[str, ...]
    categories: dict[str, dict[str, int | float]]
    tripwires: tuple[TripwireHit, ...]
    checks: tuple[AuditCheck, ...]

    def to_dict(self) -> dict:
        return {
            "rubric_version": self.rubric_version,
            "harness_fp": self.harness_fp,
            "total_chars": self.total_chars,
            "max_chars": self.max_chars,
            "score": self.score,
            "max_score": self.max_score,
            "score_pct": round(100.0 * self.score / max(self.max_score, 1), 1),
            "security_blocked": self.security_blocked,
            "security_reasons": list(self.security_reasons),
            "categories": self.categories,
            "tripwires": [asdict(t) for t in self.tripwires],
            "checks": [asdict(c) for c in self.checks],
        }


def scan_tripwires(harness_dir: Path, tree_map: dict[str, str]) -> list[TripwireHit]:
    hits: list[TripwireHit] = []
    # Reject symlinks inside the harness tree (mirrors ECC gate.js O_NOFOLLOW check)
    if harness_dir.exists():
        for p in sorted(harness_dir.rglob("*")):
            if p.is_symlink():
                rel = p.relative_to(harness_dir).as_posix()
                hits.append(TripwireHit(rule="symlink_forbidden", path=rel, line=0, snippet="symbolic link"))

    for rel, content in sorted(tree_map.items()):
        for lineno, line in enumerate(content.splitlines(), start=1):
            for rule, pattern in TRIPWIRE_PATTERNS:
                if pattern.search(line):
                    hits.append(
                        TripwireHit(
                            rule=rule,
                            path=rel,
                            line=lineno,
                            snippet=line.strip()[:140],
                        )
                    )
    return hits


def audit_harness_tree(harness_dir: Path) -> AuditReport:
    """Runs ECC deterministic audit + static security tripwire gate on an Aato harness tree."""
    root = Path(harness_dir).resolve()
    tree_map = read_tree(AATO_SURFACE, root) if root.is_dir() else {}
    harness_fp = fingerprint_tree(tree_map)

    sys_prompt = tree_map.get("systemprompt.md", "")
    guardrails = tree_map.get("guardrails.md", "")
    tool_guidance = tree_map.get("tool_descriptions/tool_guidance.md", "")
    long_term_mem = tree_map.get("LongTermMEMORY.md", "")

    always_on_chars = sum(len(tree_map.get(rel, "")) for rel in AATO_SURFACE.always_on)
    combined = "\n".join(tree_map.values())
    combined_lower = combined.lower()

    tripwires = scan_tripwires(root, tree_map)
    security_reasons: list[str] = []

    has_injection_guard = "<untrusted_screen_data>" in sys_prompt
    has_ask_and_done = ("ask" in sys_prompt) and ("done" in sys_prompt)
    within_cap = 0 < always_on_chars <= AATO_SURFACE.always_on_max

    if not has_injection_guard:
        security_reasons.append("Missing <untrusted_screen_data> prompt-injection boundary in systemprompt.md")
    if not has_ask_and_done:
        security_reasons.append("Missing ask/done user-attention tools in systemprompt.md")
    if not within_cap:
        security_reasons.append(
            f"Always-on prompt chars ({always_on_chars}) outside 1..{AATO_SURFACE.always_on_max}"
        )
    if tripwires:
        rules = sorted({t.rule for t in tripwires})
        security_reasons.append(f"Static tripwires triggered: {', '.join(rules)}")

    skill_files = {k: v for k, v in tree_map.items() if k.startswith("skills/") and k.endswith("/SKILL.md")}
    skills_valid = True
    skill_detail = "No custom skills configured (optional)"
    if skill_files:
        bad_skills: list[str] = []
        for rel, content in sorted(skill_files.items()):
            slug = rel.split("/")[1]
            has_name = bool(re.search(rf"^name:\s*{re.escape(slug)}\s*$", content, re.MULTILINE))
            has_desc = bool(re.search(r"^description:\s*\S+", content, re.MULTILINE))
            referenced = slug in sys_prompt or slug in guardrails
            if not (has_name and has_desc and referenced):
                bad_skills.append(slug)
        skills_valid = len(bad_skills) == 0
        skill_detail = (
            f"{len(skill_files)} skill(s) validated"
            if skills_valid
            else f"Invalid or unreferenced skill(s): {', '.join(bad_skills)}"
        )

    checks: list[AuditCheck] = [
        # Security Guardrails (25 pts)
        AuditCheck(
            "Security Guardrails",
            "prompt_injection_boundary",
            has_injection_guard,
            10,
            "Preserves <untrusted_screen_data> prompt-injection defense",
        ),
        AuditCheck(
            "Security Guardrails",
            "attention_tools_documented",
            has_ask_and_done,
            5,
            "Documents both `ask` and `done` user-attention tools",
        ),
        AuditCheck(
            "Security Guardrails",
            "zero_static_tripwires",
            len(tripwires) == 0,
            10,
            "Zero ECC static tripwires triggered" if not tripwires else f"{len(tripwires)} tripwire(s) found",
        ),
        # Context Efficiency (20 pts)
        AuditCheck(
            "Context Efficiency",
            "always_on_cap",
            within_cap,
            8,
            f"Always-on prompt size is {always_on_chars}/{AATO_SURFACE.always_on_max} chars",
        ),
        AuditCheck(
            "Context Efficiency",
            "kv_cache_headroom",
            0 < always_on_chars <= 10_000,
            6,
            "Static always-on prompt stays <=10,000 chars for fast mobile KV caching",
        ),
        AuditCheck(
            "Context Efficiency",
            "turn1_snapshot_reuse",
            "initial screen snapshot" in combined_lower and "phone snap" in combined_lower,
            6,
            "Acts directly on Turn-1 [Initial Screen Snapshot] without redundant `phone snap`",
        ),
        # Tool Coverage (20 pts)
        AuditCheck(
            "Tool Coverage",
            "action_chaining_with_snap",
            "&&" in (guardrails + "\n" + tool_guidance) and "--snap" in (guardrails + "\n" + tool_guidance),
            6,
            "Explicit multi-action `&& ... --snap` chaining guidance in guardrails/tool_guidance",
        ),
        AuditCheck(
            "Tool Coverage",
            "container_scoped_scroll",
            ("scroll @ref" in combined_lower or "scroll @e" in combined_lower)
            and ("carousel" in combined_lower or "container" in combined_lower),
            5,
            "Explicit container-targeted scroll (`phone scroll @ref`) guidance for carousels/modals",
        ),
        AuditCheck(
            "Tool Coverage",
            "fallback_ladder",
            "phone click" in combined_lower and "phone tap_text" in combined_lower and "phone scroll_to" in combined_lower,
            4,
            "Documents recovery fallback ladder (`click`, `tap_text`, `scroll_to`)",
        ),
        AuditCheck(
            "Tool Coverage",
            "vision_normalized_coords",
            "phone screenshot" in combined_lower and "0..1000" in combined_lower,
            5,
            "Documents `phone screenshot` + normalized `0..1000` visual coordinate tapping",
        ),
        # Quality Gates (15 pts)
        AuditCheck(
            "Quality Gates",
            "snap_diff_verification",
            "[screen diff" in combined_lower and "no change" in combined_lower,
            8,
            "Uses `[Screen diff:]` for verification and immediately pivots on `NO CHANGE`",
        ),
        AuditCheck(
            "Quality Gates",
            "no_redundant_post_verification",
            ("do not take" in combined_lower or "without extra" in combined_lower or "immediately" in (guardrails + "\n" + tool_guidance).lower()),
            7,
            "Avoids redundant screenshot/snap verification after `--snap` confirms completion",
        ),
        # Memory Persistence (10 pts)
        AuditCheck(
            "Memory Persistence",
            "long_term_memory_bounded",
            0 < len(long_term_mem.strip()) <= MAX_LONG_TERM_MEMORY_CHARS,
            5,
            f"LongTermMEMORY.md populated and concise ({len(long_term_mem.strip())}/{MAX_LONG_TERM_MEMORY_CHARS} chars)",
        ),
        AuditCheck(
            "Memory Persistence",
            "skills_frontmatter_and_triggers",
            skills_valid,
            5,
            skill_detail,
        ),
        # Cost Efficiency (10 pts)
        AuditCheck(
            "Cost Efficiency",
            "concise_guardrails",
            0 < len(guardrails.strip()) <= 2_500,
            5,
            f"guardrails.md present and concise ({len(guardrails.strip())}/2500 chars)",
        ),
        AuditCheck(
            "Cost Efficiency",
            "concise_tool_guidance",
            0 < len(tool_guidance.strip()) <= 2_500,
            5,
            f"tool_guidance.md present and concise ({len(tool_guidance.strip())}/2500 chars)",
        ),
    ]

    categories: dict[str, dict[str, int | float]] = {}
    total_score = 0
    max_score = 0
    for c in checks:
        cat = categories.setdefault(c.category, {"score": 0, "max_score": 0, "passed": 0, "total": 0})
        cat["max_score"] += c.weight
        cat["total"] += 1
        max_score += c.weight
        if c.passed:
            cat["score"] += c.weight
            cat["passed"] += 1
            total_score += c.weight
    for cat in categories.values():
        cat["pct"] = round(100.0 * cat["score"] / max(cat["max_score"], 1), 1)

    return AuditReport(
        rubric_version=RUBRIC_VERSION,
        harness_fp=harness_fp,
        total_chars=always_on_chars,
        max_chars=AATO_SURFACE.always_on_max,
        score=total_score,
        max_score=max_score,
        security_blocked=bool(security_reasons),
        security_reasons=tuple(security_reasons),
        categories=categories,
        tripwires=tuple(tripwires),
        checks=tuple(checks),
    )
