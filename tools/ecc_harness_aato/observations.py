"""ECC skill-improvement observations, health clustering, and bounded promotion gate.

Mirrors `affaan-m/ECC`'s `scripts/lib/skill-improvement/{observations,health,evaluate}.js`,
`skills/eval-harness/SKILL.md` (`pass@k` / `pass^k`), and `ecc2` bounded harness promotion.
"""

from __future__ import annotations

import json
import math
import os
import time
from collections import Counter
from dataclasses import asdict, dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Iterable

OBSERVATION_SCHEMA_VERSION = "ecc.aato-observation.v1"


@dataclass(frozen=True)
class RunObservation:
    observation_id: str
    timestamp: str
    task_id: str
    domain: str
    variant: str
    round_id: int
    trial: int
    harness_fp: str
    all_pass: bool
    n_passed: int
    n_criteria: int
    failed_criteria: tuple[str, ...]
    steps: int
    target_steps: int
    elapsed_s: float
    tokens: int = 0
    cost_usd: float = 0.0
    error: str | None = None
    done_meta: str = ""

    @property
    def criteria_rate(self) -> float:
        return self.n_passed / self.n_criteria if self.n_criteria > 0 else 0.0

    def to_dict(self) -> dict:
        d = asdict(self)
        d["schemaVersion"] = OBSERVATION_SCHEMA_VERSION
        d["failed_criteria"] = list(self.failed_criteria)
        return d

    @classmethod
    def from_dict(cls, data: dict) -> "RunObservation":
        return cls(
            observation_id=str(data["observation_id"]),
            timestamp=str(data["timestamp"]),
            task_id=str(data["task_id"]),
            domain=str(data["domain"]),
            variant=str(data["variant"]),
            round_id=int(data["round_id"]),
            trial=int(data.get("trial", 1)),
            harness_fp=str(data.get("harness_fp", "")),
            all_pass=bool(data["all_pass"]),
            n_passed=int(data["n_passed"]),
            n_criteria=int(data["n_criteria"]),
            failed_criteria=tuple(data.get("failed_criteria") or ()),
            steps=int(data["steps"]),
            target_steps=int(data["target_steps"]),
            elapsed_s=float(data["elapsed_s"]),
            tokens=int(data.get("tokens", 0)),
            cost_usd=float(data.get("cost_usd", 0.0)),
            error=data.get("error"),
            done_meta=str(data.get("done_meta", "")),
        )


def make_observation_id(task_id: str, variant: str, round_id: int, trial: int) -> str:
    return f"obs-{variant}-r{round_id}-t{trial}-{task_id}-{int(time.time() * 1000)}-{os.getpid()}"


def append_observation(path: Path, obs: RunObservation) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a", encoding="utf-8") as fh:
        fh.write(json.dumps(obs.to_dict(), ensure_ascii=False) + "\n")


def read_observations(path: Path) -> list[RunObservation]:
    if not path.is_file():
        return []
    out: list[RunObservation] = []
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            raw = json.loads(line)
            if raw.get("schemaVersion") == OBSERVATION_SCHEMA_VERSION:
                out.append(RunObservation.from_dict(raw))
        except Exception:
            continue
    return out


def pass_at_k(outcomes: Iterable[bool], k: int | None = None) -> float:
    """ECC pass@k: probability at least 1 of k trials succeeds (unbiased estimator when n >= k)."""
    vals = [bool(x) for x in outcomes]
    n = len(vals)
    if n == 0:
        return 0.0
    c = sum(vals)
    eff_k = min(n, k) if k is not None else n
    if n - c < eff_k:
        return 1.0
    return round(1.0 - math.comb(n - c, eff_k) / math.comb(n, eff_k), 4)


def pass_pow_k(outcomes: Iterable[bool], k: int | None = None) -> float:
    """ECC pass^k: probability all k independent trials succeed."""
    vals = [bool(x) for x in outcomes]
    n = len(vals)
    if n == 0:
        return 0.0
    p = sum(vals) / n
    eff_k = k if k is not None else n
    return round(p ** eff_k, 4)


def build_health_report(observations: list[RunObservation], *, variant: str | None = None) -> dict:
    """Clusters recurring failures and step overruns for ECC failure-driven amendment."""
    filtered = [o for o in observations if variant is None or o.variant == variant]
    by_task: dict[str, list[RunObservation]] = {}
    for o in filtered:
        by_task.setdefault(o.task_id, []).append(o)

    recurring_criteria: Counter[str] = Counter()
    recurring_errors: Counter[str] = Counter()
    task_summaries: list[dict] = []

    for tid, items in sorted(by_task.items()):
        outcomes = [x.all_pass for x in items]
        avg_steps = round(sum(x.steps for x in items) / len(items), 2)
        avg_elapsed = round(sum(x.elapsed_s for x in items) / len(items), 2)
        target_steps = items[0].target_steps
        failures = sum(1 for x in items if not x.all_pass)
        for x in items:
            for crit in x.failed_criteria:
                recurring_criteria[f"{tid}:{crit}"] += 1
            if x.error:
                recurring_errors[x.error] += 1
        status = "failing" if failures >= 2 else ("watch" if failures == 1 or avg_steps > target_steps else "healthy")
        task_summaries.append(
            {
                "task_id": tid,
                "domain": items[0].domain,
                "runs": len(items),
                "passed": sum(outcomes),
                "failures": failures,
                "pass_at_k": pass_at_k(outcomes),
                "pass_pow_k": pass_pow_k(outcomes),
                "avg_steps": avg_steps,
                "target_steps": target_steps,
                "avg_elapsed_s": avg_elapsed,
                "status": status,
                "failed_criteria": sorted({c for x in items for c in x.failed_criteria}),
            }
        )

    total_runs = len(filtered)
    total_passes = sum(1 for o in filtered if o.all_pass)
    overall_status = "healthy"
    if any(t["status"] == "failing" for t in task_summaries):
        overall_status = "failing"
    elif any(t["status"] == "watch" for t in task_summaries):
        overall_status = "watch"

    return {
        "schemaVersion": "ecc.aato-health.v1",
        "generatedAt": datetime.now(timezone.utc).isoformat(),
        "variant": variant or "all",
        "status": overall_status,
        "total_runs": total_runs,
        "total_passes": total_passes,
        "pass_rate": round(total_passes / total_runs, 4) if total_runs else 0.0,
        "total_steps": sum(o.steps for o in filtered),
        "total_elapsed_s": round(sum(o.elapsed_s for o in filtered), 2),
        "recurring_failed_criteria": [
            {"criterion": k, "count": v} for k, v in recurring_criteria.most_common(12)
        ],
        "recurring_errors": [{"error": k, "count": v} for k, v in recurring_errors.most_common(8)],
        "tasks": task_summaries,
    }


def evaluate_promotion(
    baseline_obs: list[RunObservation],
    candidate_obs: list[RunObservation],
    *,
    max_regressions: int = 0,
    min_win_rate: float = 0.0,
) -> dict:
    """ECC bounded paired promotion gate (mirrors ecc2 + skill-improvement/evaluate.js).

    A candidate promotes ONLY when:
    1. Every paired task has zero pass-rate / criteria regressions (`regressions <= max_regressions`).
    2. Overall criteria pass rate improves, OR pass rate ties AND total steps drop (or elapsed_s drops >=5% on step tie).
    3. Per-task win rate meets `min_win_rate`.
    """
    base_by_task: dict[str, list[RunObservation]] = {}
    cand_by_task: dict[str, list[RunObservation]] = {}
    for o in baseline_obs:
        base_by_task.setdefault(o.task_id, []).append(o)
    for o in candidate_obs:
        cand_by_task.setdefault(o.task_id, []).append(o)

    paired_tasks = sorted(set(base_by_task) & set(cand_by_task))
    if not paired_tasks:
        return {
            "decision": "insufficient-data",
            "promote": False,
            "reason": "No overlapping paired tasks between baseline and candidate",
            "regressions": 0,
            "wins": 0,
            "ties": 0,
            "per_task": [],
        }

    regressions = 0
    wins = 0
    ties = 0
    per_task: list[dict] = []

    base_total_pass = 0.0
    cand_total_pass = 0.0
    base_total_crit = 0.0
    cand_total_crit = 0.0
    base_total_steps = 0.0
    cand_total_steps = 0.0
    base_total_elapsed = 0.0
    cand_total_elapsed = 0.0

    for tid in paired_tasks:
        b = base_by_task[tid]
        c = cand_by_task[tid]
        b_pass = sum(x.all_pass for x in b) / len(b)
        c_pass = sum(x.all_pass for x in c) / len(c)
        b_crit = sum(x.criteria_rate for x in b) / len(b)
        c_crit = sum(x.criteria_rate for x in c) / len(c)
        b_steps = sum(x.steps for x in b) / len(b)
        c_steps = sum(x.steps for x in c) / len(c)
        b_elapsed = sum(x.elapsed_s for x in b) / len(b)
        c_elapsed = sum(x.elapsed_s for x in c) / len(c)

        base_total_pass += b_pass
        cand_total_pass += c_pass
        base_total_crit += b_crit
        cand_total_crit += c_crit
        base_total_steps += b_steps
        cand_total_steps += c_steps
        base_total_elapsed += b_elapsed
        cand_total_elapsed += c_elapsed

        if c_pass < b_pass - 1e-9 or c_crit < b_crit - 1e-9:
            outcome = "regression"
            regressions += 1
        elif c_pass > b_pass + 1e-9 or c_crit > b_crit + 1e-9 or (c_steps < b_steps - 1e-9):
            outcome = "win"
            wins += 1
        elif c_steps > b_steps + 1e-9:
            # Step increase without accuracy gain is a mild regression on efficiency
            outcome = "step_regression"
            ties += 1
        elif c_elapsed < b_elapsed * 0.95:
            outcome = "win"
            wins += 1
        else:
            outcome = "tie"
            ties += 1

        per_task.append(
            {
                "task_id": tid,
                "outcome": outcome,
                "baseline": {"pass_rate": round(b_pass, 3), "criteria_rate": round(b_crit, 3), "avg_steps": round(b_steps, 2), "avg_elapsed_s": round(b_elapsed, 2)},
                "candidate": {"pass_rate": round(c_pass, 3), "criteria_rate": round(c_crit, 3), "avg_steps": round(c_steps, 2), "avg_elapsed_s": round(c_elapsed, 2)},
            }
        )

    n = len(paired_tasks)
    pass_delta = round((cand_total_pass - base_total_pass) / n, 4)
    crit_delta = round((cand_total_crit - base_total_crit) / n, 4)
    step_delta = round(cand_total_steps - base_total_steps, 2)
    elapsed_delta = round(cand_total_elapsed - base_total_elapsed, 2)
    win_rate = round(wins / n, 4)

    improved = (
        pass_delta > 0
        or crit_delta > 0
        or (pass_delta == 0 and crit_delta == 0 and step_delta < 0)
        or (pass_delta == 0 and crit_delta == 0 and step_delta == 0 and elapsed_delta < -0.5)
    )

    if regressions > max_regressions:
        promote = False
        decision = "rollback-regression"
        reason = f"Rejected: {regressions} task regression(s) exceeded max_regressions={max_regressions}"
    elif not improved:
        promote = False
        decision = "keep-baseline"
        reason = (
            f"No net gain (pass_delta={pass_delta:+.3f}, crit_delta={crit_delta:+.3f}, "
            f"step_delta={step_delta:+.2f}, elapsed_delta={elapsed_delta:+.2f}s)"
        )
    elif win_rate < min_win_rate:
        promote = False
        decision = "keep-baseline"
        reason = f"Win rate {win_rate:.2f} below min_win_rate={min_win_rate:.2f}"
    else:
        promote = True
        decision = "promote-amendment"
        reason = (
            f"Promoted: 0 regressions, pass_delta={pass_delta:+.3f}, crit_delta={crit_delta:+.3f}, "
            f"step_delta={step_delta:+.2f}, elapsed_delta={elapsed_delta:+.2f}s"
        )

    return {
        "decision": decision,
        "promote": promote,
        "reason": reason,
        "paired_tasks": n,
        "regressions": regressions,
        "wins": wins,
        "ties": ties,
        "win_rate": win_rate,
        "delta": {
            "pass_rate": pass_delta,
            "criteria_rate": crit_delta,
            "total_steps": step_delta,
            "total_elapsed_s": elapsed_delta,
        },
        "per_task": per_task,
    }
