"""CLI entrypoint for running Google Research Harness² against Aato."""

from __future__ import annotations

import argparse
import json
import os
import shutil
import sys
from pathlib import Path

from harness2.core import judge, report, tree as harness_tree
from harness2.core.proposer import Proposer
from harness2.core.schedule import mode_token, run_domain
from harness2.core.spec import ChannelSpec

from .adapter import BASE_HARNESS_DIR, AatoBenchmarkAdapter, MockAatoProposer, OpenCodeCliProposer
from .substrate import AATO_SURFACE, AatoSubstrate, fingerprint_tree
from .tasks import AATO_TASKS, tasks_by_domain


def _resolve_api_key(provider: str) -> str:
    env_map = {
        "opencode-go": ("OPENCODE_GO_API_KEY", "OPENCODE_API_KEY"),
        "opencode-zen": ("OPENCODE_ZEN_API_KEY", "OPENCODE_API_KEY"),
        "openrouter": ("OPENROUTER_API_KEY",),
        "openai": ("OPENAI_API_KEY",),
        "anthropic": ("ANTHROPIC_API_KEY",),
        "gemini": ("GEMINI_API_KEY", "GOOGLE_API_KEY"),
    }.get(provider, ("OPENCODE_GO_API_KEY",))
    for var in env_map:
        v = os.environ.get(var, "").strip()
        if v:
            return v
    for p in (Path.home() / ".local/share/opencode/auth.json", Path.home() / ".pi/agent/auth.json"):
        if p.is_file():
            try:
                data = json.loads(p.read_text(encoding="utf-8"))
                entry = data.get(provider)
                if entry is None and provider.startswith("opencode"):
                    entry = data.get("opencode")
                if isinstance(entry, dict):
                    k = str(entry.get("key") or entry.get("apiKey") or "").strip()
                    if k:
                        return k
            except Exception:
                pass
    return ""


def _cmd_run(args: argparse.Namespace) -> int:
    out_dir = Path(args.output).expanduser().resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    grouped = tasks_by_domain(args.domain or None)
    if args.tasks:
        wanted = {t.strip() for t in args.tasks.split(",") if t.strip()}
        grouped = {
            dom: [t for t in items if t.task_id in wanted]
            for dom, items in grouped.items()
        }
        grouped = {d: items for d, items in grouped.items() if items}
    if not grouped:
        print("No matching Aato tasks selected.", file=sys.stderr)
        return 1

    api_key = "" if args.mock else _resolve_api_key(args.provider)
    if not args.mock and not api_key:
        print(f"Missing API key for provider={args.provider}", file=sys.stderr)
        return 1

    prop_chan = (
        ChannelSpec("opencode", "local/deterministic")
        if args.mock
        else ChannelSpec(args.improver_channel, args.improver_model, effort=args.improver_effort)
    )

    all_task_ids = [t.task_id for items in grouped.values() for t in items]
    adapter = AatoBenchmarkAdapter(
        runs_root=out_dir / "runs",
        backend="mock" if args.mock else "emulator",
        serial=args.serial,
        provider=args.provider,
        model=args.model,
        reasoning_effort=args.effort,
        api_key=api_key,
        proposer_channel=prop_chan,
        task_ids=all_task_ids,
        timeout_s=args.timeout,
    )
    if not args.mock:
        adapter.substrate.preflight()

    if args.mock:
        proposer: Proposer = MockAatoProposer(prop_chan)
    elif args.improver_channel == "opencode" and shutil.which("opencode"):
        proposer = OpenCodeCliProposer(prop_chan, audit_dir=out_dir / "proposer_audit")
    else:
        proposer = Proposer(prop_chan, audit_dir=out_dir / "proposer_audit")
    modes = ("agg", "seq") if args.mode == "both" else (mode_token(args.mode),)

    domain_results: dict[str, dict] = {}
    all_selections: list[dict] = []
    for domain, items in grouped.items():
        tids = [t.task_id for t in items]
        res = run_domain(
            domain,
            tids,
            args.k,
            adapter=adapter,
            prop=proposer,
            runs_root=adapter.spec.runs_root,
            library_root=out_dir / "library" / f"k{args.k}",
            modes=modes,
        )
        domain_results[domain] = res
        # Collect committed selections for THIS sweep (k + modes + tids) for ground-truth grading
        seen_sel_keys: set[tuple] = set()
        for sel_file in sorted((adapter.spec.runs_root).rglob("selection.json")):
            try:
                sel = json.loads(sel_file.read_text(encoding="utf-8"))
                sel_k = sel.get("k")
                sel_mode = sel.get("mode")
                sel_tid = sel.get("task_id")
                sel_key = (sel_tid, sel_mode, sel_k)
                if sel_tid in tids and sel_k == args.k and sel_mode in modes and sel_key not in seen_sel_keys:
                    seen_sel_keys.add(sel_key)
                    all_selections.append(sel)
            except Exception:
                pass

    scored = judge.judge_selections(adapter, all_selections, parallel=1 if not args.mock else 4)
    summaries = report.summarise(scored)
    summary_payload = {
        "backend": "mock" if args.mock else "emulator",
        "k": args.k,
        "modes": list(modes),
        "execution_count": adapter.execution_count,
        "editor_calls": len(proposer._calls),
        "domains": domain_results,
        "scored": [
            {
                "task_id": r.task_id,
                "mode": r.mode,
                "k": r.k,
                "label": r.label,
                "n_passed": r.n_passed,
                "n_criteria": r.n_criteria,
                "all_pass": r.all_pass,
                "error": r.error,
                "raw": r.raw,
            }
            for r in scored
        ],
        "report_summaries": [s.__dict__ for s in summaries],
    }
    report_path = out_dir / "aato_harness2_report.json"
    report_path.write_text(json.dumps(summary_payload, indent=2) + "\n", encoding="utf-8")
    print(report.render(summaries))
    print(f"\nReport written to {report_path}")
    failed = sum(int(d.get("failed", 0)) for d in domain_results.values())
    return int(failed > 0)


def _cmd_push(args: argparse.Namespace) -> int:
    src = Path(args.harness_dir).expanduser().resolve()
    tree_map = harness_tree.read_tree(AATO_SURFACE, src)
    harness_tree.validate(AATO_SURFACE, tree_map, allow_subagents=False)
    sub = AatoSubstrate(serial=args.serial)
    sub.preflight()
    fp = sub.push_to_device(src)
    print(f"Pushed validated Aato harness tree ({len(tree_map)} files, fp={fp}) to {args.serial}")
    return 0


def _cmd_apply(args: argparse.Namespace) -> int:
    src = Path(args.harness_dir).expanduser().resolve()
    tree_map = harness_tree.read_tree(AATO_SURFACE, src)
    harness_tree.validate(AATO_SURFACE, tree_map, allow_subagents=False)
    dest = BASE_HARNESS_DIR
    if dest.exists():
        shutil.rmtree(dest)
    harness_tree.write_tree(AATO_SURFACE, tree_map, dest, stubs=False)
    fp = fingerprint_tree(tree_map)
    print(f"Applied adopted harness tree ({len(tree_map)} files, fp={fp}) into {dest}")
    return 0


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Optimize and evaluate Aato using Google Research Harness².")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p_run = sub.add_parser("run", help="Run Harness² Propose-Probe-Compose + Library + Judge on Aato tasks.")
    p_run.add_argument("--output", default="runs/aato-harness2")
    p_run.add_argument("--k", type=int, default=1)
    p_run.add_argument("--mode", choices=("parallel", "sequential", "both"), default="sequential")
    p_run.add_argument("--domain", default="", help="Optional domain filter (banking|scrolling|webview|vision|input).")
    p_run.add_argument("--tasks", default="", help="Comma-separated task IDs.")
    p_run.add_argument("--mock", action="store_true", help="Run deterministic $0 offline smoke test.")
    p_run.add_argument("--serial", default="emulator-5554")
    p_run.add_argument("--provider", default="opencode-go")
    p_run.add_argument("--model", default="muse-ember-1.1")
    p_run.add_argument("--effort", choices=("off", "low", "medium", "high"), default="medium")
    p_run.add_argument("--improver-channel", choices=("opencode", "claude_cli"), default="opencode")
    p_run.add_argument("--improver-model", default="opencode-go/muse-ember-1.1")
    p_run.add_argument("--improver-effort", choices=("off", "low", "medium", "high"), default="medium")
    p_run.add_argument("--timeout", type=int, default=60)
    p_run.set_defaults(func=_cmd_run)

    p_push = sub.add_parser("push", help="Validate and push a Harness² tree into Aato on Android via adb.")
    p_push.add_argument("harness_dir")
    p_push.add_argument("--serial", default="emulator-5554")
    p_push.set_defaults(func=_cmd_push)

    p_apply = sub.add_parser("apply", help="Promote a validated Harness² tree into tools/harness2_aato/base_harness.")
    p_apply.add_argument("harness_dir")
    p_apply.set_defaults(func=_cmd_apply)

    args = ap.parse_args(argv)
    return int(args.func(args))


if __name__ == "__main__":
    raise SystemExit(main())
