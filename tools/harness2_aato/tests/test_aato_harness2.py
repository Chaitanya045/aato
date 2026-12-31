"""End-to-end tests proving Aato integrates cleanly with Google Research Harness²."""

from __future__ import annotations

import json
import sys
from pathlib import Path

import pytest
from harness2.core import tree as harness_tree
from harness2.core.proposer import ProposerError
from harness2.core.spec import ChannelSpec

from tools.harness2_aato.adapter import BASE_HARNESS_DIR, AatoBenchmarkAdapter, OpenCodeCliProposer
from tools.harness2_aato.cli import _resolve_api_key, main as cli_main
from tools.harness2_aato.substrate import AATO_SURFACE, render_aato_trajectory
from tools.harness2_aato.tasks import AATO_TASKS


def test_base_harness_validates_against_harness2_surface():
    tree_map = harness_tree.read_tree(AATO_SURFACE, BASE_HARNESS_DIR)
    assert "systemprompt.md" in tree_map
    assert "guardrails.md" in tree_map
    assert "LongTermMEMORY.md" in tree_map
    assert "tool_descriptions/tool_guidance.md" in tree_map

    harness_tree.validate(AATO_SURFACE, tree_map, allow_subagents=False)
    adapter = AatoBenchmarkAdapter(Path("/tmp/aato-h2-val"), backend="mock")
    adapter.validate_tree(tree_map)


def test_validate_tree_rejects_missing_prompt_injection_defense():
    adapter = AatoBenchmarkAdapter(Path("/tmp/aato-h2-val2"), backend="mock")
    with pytest.raises(ValueError, match="untrusted_screen_data"):
        adapter.validate_tree({"systemprompt.md": "Use ask and done."})


def test_trajectory_renderer_maps_aato_messages_to_harness2_grammar():
    messages = [
        {"role": "system", "content": "sys"},
        {"role": "user", "content": "Tap View Statement"},
        {
            "role": "assistant",
            "content": "Tapping @e2 now",
            "tool_calls": [
                {
                    "id": "tc_1",
                    "type": "function",
                    "function": {"name": "sh", "arguments": '{"status":"Tap","command":"phone tap @e2 --snap"}'},
                }
            ],
        },
        {"role": "tool", "tool_call_id": "tc_1", "content": "exit=0\nTapped @e2"},
        {"role": "tool", "tool_call_id": "tc_2", "content": "exit=2\n[MID_CHAIN_ABORT] popup"},
    ]
    rendered = render_aato_trajectory(messages)
    assert "[ACTION] sh(" in rendered
    assert "[OBSERVATION]\nexit=0" in rendered
    assert "[ERROR]\nexit=2" in rendered


def test_all_ten_tasks_pass_in_mock_harness2_pipeline(tmp_path: Path):
    out_dir = tmp_path / "h2-all"
    rc = cli_main([
        "run",
        "--mock",
        "--output", str(out_dir),
        "--k", "1",
        "--mode", "sequential",
    ])
    assert rc == 0
    report_path = out_dir / "aato_harness2_report.json"
    data = json.loads(report_path.read_text(encoding="utf-8"))
    assert len(data["scored"]) == len(AATO_TASKS)
    for row in data["scored"]:
        assert row["n_criteria"] > 0
        assert row["all_pass"] is True, f"Task {row['task_id']} failed in mock mode: {row}"

    # Re-running with a different mode into the same output dir must NOT pollute with prior mode's selections
    rc2 = cli_main([
        "run",
        "--mock",
        "--output", str(out_dir),
        "--k", "1",
        "--mode", "parallel",
        "--tasks", "bank_obscured",
    ])
    assert rc2 == 0
    data2 = json.loads(report_path.read_text(encoding="utf-8"))
    assert len(data2["scored"]) == 1
    assert data2["scored"][0]["mode"] == "agg"
    assert data2["scored"][0]["task_id"] == "bank_obscured"


def test_opencode_cli_proposer_raises_proposer_error_and_cleans_staging_on_failure(tmp_path: Path):
    ctx_dir = tmp_path / "ctx"
    (ctx_dir / "harness").mkdir(parents=True)
    (ctx_dir / "harness" / "guardrails.md").write_text("- rule\n", encoding="utf-8")

    # Pass a failing command (`false`) via a tiny script so opencode exits non-zero
    fake_bin = tmp_path / "fake_opencode"
    fake_bin.write_text(f"#!{sys.executable}\nimport sys\nsys.stderr.write('auth failed')\nsys.exit(1)\n", encoding="utf-8")
    fake_bin.chmod(0o755)

    prop = OpenCodeCliProposer(
        ChannelSpec("opencode", "opencode-go/muse-ember-1.1", effort="low"),
        opencode_bin=str(fake_bin),
    )
    with pytest.raises(ProposerError, match="auth failed"):
        prop.call("test mission", ctx_dir, "inv1.a1", harvest="context/harness")
    assert prop._temp_dirs == []


def test_resolve_api_key_does_not_leak_opencode_key_to_third_party_provider(monkeypatch, tmp_path: Path):
    monkeypatch.delenv("OPENROUTER_API_KEY", raising=False)
    monkeypatch.delenv("OPENCODE_GO_API_KEY", raising=False)
    monkeypatch.setattr(Path, "home", lambda: tmp_path)
    auth = tmp_path / ".local/share/opencode/auth.json"
    auth.parent.mkdir(parents=True)
    auth.write_text(json.dumps({"opencode-go": {"key": "secret-opencode-key"}}), encoding="utf-8")

    assert _resolve_api_key("opencode-go") == "secret-opencode-key"
    assert _resolve_api_key("openrouter") == ""
