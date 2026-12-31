"""CLI entrypoint for Aato's standalone ECC Harness Optimizer, Audit, Push, Apply, and Capsule Verifier."""

from __future__ import annotations

import argparse
import json
import os
import shutil
import sys
from pathlib import Path

from .audit import audit_harness_tree
from .capsule import verify_capsule, verify_receipt
from .optimizer import EccHarnessOptimizer, MockEccProposer
from .proposer import BaseProposer, ChannelSpec, ClaudeCliProposer, OpenCodeCliProposer
from .runner import BASE_HARNESS_DIR, AatoBenchmarkRunner
from .substrate import AatoSubstrate
from .tasks import tasks_by_domain
from .tree import AATO_SURFACE, fingerprint_tree, read_tree, validate_tree, write_tree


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


def _cmd_audit(args: argparse.Namespace) -> int:
    report = audit_harness_tree(Path(args.harness_dir))
    if args.format == "json":
        print(json.dumps(report.to_dict(), indent=2))
    else:
        print(f"ECC Harness Audit ({report.rubric_version}) :: fp={report.harness_fp}")
        print(
            f"Score: {report.score}/{report.max_score} "
            f"({100.0 * report.score / max(report.max_score, 1):.1f}%) | "
            f"Chars: {report.total_chars}/{report.max_chars}"
        )
        print(f"Security Gate: {'BLOCKED' if report.security_blocked else 'PASS'}")
        for cat, data in report.categories.items():
            print(f"  - {cat}: {data['score']}/{data['max_score']} ({data['pct']}%)")
        if report.tripwires:
            print("Tripwires:")
            for tw in report.tripwires:
                print(f"  ! [{tw.rule}] {tw.path}:{tw.line} :: {tw.snippet}")
    return 1 if report.security_blocked else 0


def _cmd_verify(args: argparse.Namespace) -> int:
    out_dir = Path(args.run_dir).resolve()
    capsule_ver = verify_capsule(out_dir / "capsule")
    receipt_path = out_dir / "receipt.json"
    if not receipt_path.is_file():
        print(json.dumps({"capsule": capsule_ver, "receipt": {"ok": False, "code": "receipt.missing"}}, indent=2))
        return 1
    receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    receipt_ver = verify_receipt(receipt, out_dir / "capsule")
    payload = {"capsule": capsule_ver, "receipt": receipt_ver}
    print(json.dumps(payload, indent=2))
    return 0 if (capsule_ver["ok"] and receipt_ver["ok"]) else 1


def _cmd_push(args: argparse.Namespace) -> int:
    src = Path(args.harness_dir).expanduser().resolve()
    audit = audit_harness_tree(src)
    if audit.security_blocked:
        print(f"Refusing to push blocked harness ({'; '.join(audit.security_reasons)})", file=sys.stderr)
        return 1
    tree_map = read_tree(AATO_SURFACE, src)
    validate_tree(AATO_SURFACE, tree_map)
    sub = AatoSubstrate(serial=args.serial)
    sub.preflight()
    fp = sub.push_to_device(src)
    print(
        f"Pushed validated Aato harness tree ({len(tree_map)} files, fp={fp}, "
        f"audit={audit.score}/{audit.max_score}) to {args.serial}"
    )
    return 0


def _cmd_apply(args: argparse.Namespace) -> int:
    src = Path(args.harness_dir).expanduser().resolve()
    audit = audit_harness_tree(src)
    if audit.security_blocked:
        print(f"Refusing to apply blocked harness ({'; '.join(audit.security_reasons)})", file=sys.stderr)
        return 1
    tree_map = read_tree(AATO_SURFACE, src)
    validate_tree(AATO_SURFACE, tree_map)
    dest = Path(args.dest).expanduser().resolve() if args.dest else BASE_HARNESS_DIR
    if dest.exists():
        shutil.rmtree(dest)
    write_tree(AATO_SURFACE, tree_map, dest)
    fp = fingerprint_tree(tree_map)
    print(
        f"Applied adopted harness tree ({len(tree_map)} files, fp={fp}, "
        f"audit={audit.score}/{audit.max_score}) into {dest}"
    )
    return 0


def _cmd_run(args: argparse.Namespace) -> int:
    out_dir = Path(args.output).expanduser().resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    grouped = tasks_by_domain(args.domain or None)
    if args.tasks:
        wanted = [t.strip() for t in args.tasks.split(",") if t.strip()]
        task_ids = [t for t in wanted if any(item.task_id == t for items in grouped.values() for item in items)]
    else:
        task_ids = [item.task_id for items in grouped.values() for item in items]

    if not task_ids:
        print("No matching Aato tasks selected.", file=sys.stderr)
        return 1

    api_key = "" if args.mock else _resolve_api_key(args.provider)
    if not args.mock and not api_key:
        print(f"Missing API key for provider={args.provider}", file=sys.stderr)
        return 1

    seed_dir = Path(args.seed_harness).expanduser().resolve() if args.seed_harness else BASE_HARNESS_DIR
    prop_chan = (
        ChannelSpec("opencode", "local/deterministic")
        if args.mock
        else ChannelSpec(args.improver_channel, args.improver_model, effort=args.improver_effort)
    )

    runner = AatoBenchmarkRunner(
        runs_root=out_dir / "runs",
        backend="mock" if args.mock else "emulator",
        serial=args.serial,
        provider=args.provider,
        model=args.model,
        reasoning_effort=args.effort,
        api_key=api_key,
        task_ids=task_ids,
        timeout_s=args.timeout,
        base_harness_dir=seed_dir,
    )
    if not args.mock:
        runner.substrate.preflight()

    proposer: BaseProposer
    if args.mock:
        proposer = MockEccProposer(prop_chan)
    elif args.improver_channel == "claude_cli":
        proposer = ClaudeCliProposer(prop_chan, audit_dir=out_dir / "proposer_audit")
    else:
        proposer = OpenCodeCliProposer(prop_chan, audit_dir=out_dir / "proposer_audit")

    optimizer = EccHarnessOptimizer(
        adapter=runner,
        proposer=proposer,
        out_dir=out_dir,
        seed_harness_dir=seed_dir,
        task_ids=task_ids,
        rounds=args.rounds,
        trials_per_round=args.trials,
    )
    summary = optimizer.run()
    print((out_dir / "EVAL_REPORT.md").read_text(encoding="utf-8"))
    print(f"Report written to {out_dir / 'ecc_harness_report.json'}")
    return 0 if summary["status"] != "BLOCKED" else 1


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description="Optimize, audit, push, and verify Aato harnesses with ECC.")
    sub = ap.add_subparsers(dest="cmd", required=True)

    p_audit = sub.add_parser("audit", help="Run deterministic ECC harness audit & static tripwire scan.")
    p_audit.add_argument("harness_dir")
    p_audit.add_argument("--format", choices=("text", "json"), default="text")
    p_audit.set_defaults(func=_cmd_audit)

    p_verify = sub.add_parser("verify", help="Verify tamper-evident execution capsule and offline receipt.")
    p_verify.add_argument("run_dir")
    p_verify.set_defaults(func=_cmd_verify)

    p_push = sub.add_parser("push", help="Audit, validate, and push a harness tree to Aato on Android via adb.")
    p_push.add_argument("harness_dir")
    p_push.add_argument("--serial", default="emulator-5554")
    p_push.set_defaults(func=_cmd_push)

    p_apply = sub.add_parser("apply", help="Promote an audited harness tree into tools/ecc_harness_aato/base_harness.")
    p_apply.add_argument("harness_dir")
    p_apply.add_argument("--dest", default="", help="Optional destination override (defaults to base_harness).")
    p_apply.set_defaults(func=_cmd_apply)

    p_run = sub.add_parser("run", help="Run ECC eval-driven optimization loop on Aato tasks.")
    p_run.add_argument("--output", default="runs/aato-ecc")
    p_run.add_argument("--seed-harness", default="")
    p_run.add_argument("--rounds", type=int, default=2)
    p_run.add_argument("--trials", type=int, default=1)
    p_run.add_argument("--domain", default="")
    p_run.add_argument("--tasks", default="")
    p_run.add_argument("--mock", action="store_true")
    p_run.add_argument("--serial", default="emulator-5554")
    p_run.add_argument("--provider", default="opencode-go")
    p_run.add_argument("--model", default="muse-ember-1.1")
    p_run.add_argument("--effort", choices=("off", "low", "medium", "high"), default="low")
    p_run.add_argument("--improver-channel", choices=("opencode", "claude_cli"), default="opencode")
    p_run.add_argument("--improver-model", default="opencode-go/muse-ember-1.1")
    p_run.add_argument("--improver-effort", choices=("off", "low", "medium", "high"), default="medium")
    p_run.add_argument("--timeout", type=int, default=60)
    p_run.set_defaults(func=_cmd_run)

    args = ap.parse_args(argv)
    return int(args.func(args))


if __name__ == "__main__":
    raise SystemExit(main())
