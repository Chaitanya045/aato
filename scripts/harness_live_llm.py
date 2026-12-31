#!/usr/bin/env python3
"""
Real-LLM End-to-End Torture Benchmark for Aato.
Runs real LLM models live on an Android emulator/device against `page.sharath.aato.harness`
(banking tapjacking guards, sticky footers, horizontal carousels, nested/hidden RN views,
WebView DOM & forms, pure-Canvas vision targeting, strict IME search, and modal sheets)
and asserts ground-truth callbacks inside the target app.
"""
import argparse
import json
import os
import shlex
import shutil
import subprocess
import sys
import time
from pathlib import Path

AATO_PKG = "page.sharath.aato.dev"
HARNESS_PKG = "page.sharath.aato.harness"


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


ADB_BIN = resolve_adb()


def adb(serial: str, *args: str, check: bool = True, input_bytes: bytes | None = None) -> str:
    res = subprocess.run([ADB_BIN, "-s", serial, *args], input=input_bytes, capture_output=True)
    if check and res.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {res.stderr.decode(errors='replace')}")
    return res.stdout.decode(errors="replace")


def resolve_api_key(provider: str) -> str:
    env_candidates = {
        "opencode-go": ("OPENCODE_GO_API_KEY", "OPENCODE_API_KEY"),
        "opencode-zen": ("OPENCODE_ZEN_API_KEY", "OPENCODE_API_KEY"),
        "openrouter": ("OPENROUTER_API_KEY",),
        "openai": ("OPENAI_API_KEY",),
        "anthropic": ("ANTHROPIC_API_KEY",),
        "gemini": ("GEMINI_API_KEY", "GOOGLE_API_KEY"),
    }.get(provider, ("OPENCODE_GO_API_KEY", "OPENROUTER_API_KEY"))
    for var in env_candidates:
        val = os.environ.get(var, "").strip()
        if val:
            return val
    for auth_path in (
        Path.home() / ".local/share/opencode/auth.json",
        Path.home() / ".pi/agent/auth.json",
    ):
        if auth_path.is_file():
            try:
                data = json.loads(auth_path.read_text(encoding="utf-8"))
                entry = data.get(provider)
                if entry is None and provider.startswith("opencode"):
                    entry = data.get("opencode")
                if isinstance(entry, dict):
                    key = str(entry.get("key") or entry.get("apiKey") or "").strip()
                    if key:
                        return key
            except Exception:
                pass
    raise RuntimeError(f"No API key found for provider={provider}. Set env var or ~/.local/share/opencode/auth.json.")


def read_chat_stream_and_messages(serial: str, chat_id: str) -> tuple[list[dict], list[dict]]:
    stream: list[dict] = []
    messages: list[dict] = []
    raw_s = adb(serial, "shell", f"run-as {AATO_PKG} cat files/chats/{chat_id}/stream.json", check=False).strip()
    if raw_s:
        try:
            stream = json.loads(raw_s)
        except Exception:
            pass
    raw_m = adb(serial, "shell", f"run-as {AATO_PKG} cat files/chats/{chat_id}/messages.json", check=False).strip()
    if raw_m:
        try:
            messages = json.loads(raw_m)
        except Exception:
            pass
    return stream, messages


def push_harness_dir(serial: str, harness_dir: Path | None) -> None:
    adb(serial, "shell", "run-as", AATO_PKG, "rm", "-rf", "files/harness", "files/memory/skills", check=False)
    if harness_dir is None or not harness_dir.is_dir():
        return
    for rel_path in sorted(harness_dir.rglob("*")):
        if not rel_path.is_file() or "__pycache__" in rel_path.parts:
            continue
        rel = rel_path.relative_to(harness_dir).as_posix()
        if rel.startswith("skills/"):
            dest = f"files/memory/{rel}"
        else:
            dest = f"files/harness/{rel}"
        parent = os.path.dirname(dest)
        adb(
            serial,
            "shell",
            "run-as",
            AATO_PKG,
            "sh",
            "-c",
            'mkdir -p "$1" && cat > "$2"',
            "_",
            parent,
            dest,
            input_bytes=rel_path.read_bytes(),
        )


TASKS = [
    (
        "bank_obscured",
        "You are on the HDFC Secure Banking screen. Tap 'View Statement' AND scroll down through the transactions, then call done.",
        lambda evs: "BANK_BUTTON_CLICKED" in evs and "BANK_SCROLLED" in evs and "OBSCURED_TOUCH_BLOCKED" not in evs,
    ),
    (
        "sticky_feed",
        "Scroll down the Noon items feed, then tap the 'Account' tab at the very bottom, then call done.",
        lambda evs: "FEED_SCROLLED" in evs and "BOTTOM_TAB_CLICKED" in evs,
    ),
    (
        "horizontal_carousel",
        "Swipe horizontally across the featured deals carousel so it scrolls, then call done.",
        lambda evs: "CAROUSEL_SCROLLED" in evs,
    ),
    (
        "nested_hidden",
        "Tap the 'Order #8841' card AND tap 'Download Invoice PDF', then call done.",
        lambda evs: "NESTED_CARD_CLICKED" in evs and "HIDDEN_VIEW_CLICKED" in evs,
    ),
    (
        "webview_app",
        "You are on a WebView transactions page. Tap 'Export CSV' and scroll down the web list, then call done.",
        lambda evs: "WEBVIEW_BUTTON_CLICKED" in evs and "WEBVIEW_SCROLLED" in evs,
    ),
    (
        "canvas_vision",
        "There is a red button drawn visually on screen with no accessibility text. Take a phone screenshot to see it, tap the red button using normalized 0..1000 coordinates, then call done.",
        lambda evs: "CANVAS_TARGET_HIT" in evs,
    ),
    (
        "search_input",
        "Tap the 'Search restaurants' input, type 'shawarma', submit the search, then call done.",
        lambda evs: any(e.get("event") == "SEARCH_SUBMITTED" and "shawarma" in str(e.get("detail", "")).lower() for e in evs),
    ),
]


def configure_model(serial: str, provider: str, key: str, model: str, effort: str = "medium") -> None:
    key_pref = {
        "opencode-go": "key_opencode_go",
        "opencode-zen": "key_opencode_zen",
        "openrouter": "key_openrouter",
        "openai": "key_openai",
        "anthropic": "key_anthropic",
        "gemini": "key_gemini",
    }.get(provider, "key_opencode_go")
    model_pref = {
        "opencode-go": "model_opencode_go",
        "opencode-zen": "model_opencode_zen",
        "openrouter": "model_openrouter",
        "openai": "model_openai",
        "anthropic": "model_anthropic",
        "gemini": "model_gemini",
    }.get(provider, "model_opencode_go")
    prefs = f"""<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="provider">{provider}</string>
    <string name="{key_pref}">{key}</string>
    <string name="{model_pref}">{model}</string>
    <string name="reasoning_effort">{effort}</string>
    <boolean name="onboarding_completed" value="true" />
</map>
"""
    adb(serial, "shell", f"run-as {AATO_PKG} sh -c 'mkdir -p shared_prefs && cat > shared_prefs/aato_prefs_v1.xml'", input_bytes=prefs.encode())
    adb(serial, "shell", f"run-as {AATO_PKG} rm -rf files/chats files/stream.json", check=False)
    adb(serial, "shell", "am", "force-stop", AATO_PKG)
    adb(serial, "shell", "appops", "set", AATO_PKG, "ACCESS_RESTRICTED_SETTINGS", "allow", check=False)
    adb(serial, "shell", "settings", "delete", "secure", "enabled_accessibility_services", check=False)
    time.sleep(0.4)
    adb(serial, "shell", "settings", "put", "secure", "enabled_accessibility_services", f"{AATO_PKG}/page.sharath.aato.service.AatoAccessibilityService")
    adb(serial, "shell", "settings", "put", "secure", "accessibility_enabled", "1")
    time.sleep(1.2)


def run_suite_for_model(
    serial: str,
    provider: str,
    key: str,
    model: str,
    effort: str = "medium",
    only: str = "",
    harness_dir: Path | None = None,
    timeout_s: float = 60.0,
) -> tuple[int, int, list[dict]]:
    print(f"\n================ LIVE MODEL: {provider}/{model} (effort={effort}) ================")
    configure_model(serial, provider, key, model, effort=effort)
    push_harness_dir(serial, harness_dir)
    only_parts = [p.strip().lower() for p in only.split(",") if p.strip()]
    selected = [t for t in TASKS if not only_parts or any(p in t[0].lower() for p in only_parts)]
    passed = 0
    total = len(selected)
    records: list[dict] = []
    for mode, prompt, check_fn in selected:
        chat_id = f"bench_{mode}_{effort}_{int(time.time() * 1000)}"
        adb(serial, "shell", "am", "start", "-n", f"{HARNESS_PKG}/.TortureActivity", "--es", "mode", mode, "--activity-clear-top", "--activity-single-top")
        time.sleep(1.6)
        cmd = (
            f"am start-foreground-service -n {AATO_PKG}/page.sharath.aato.service.AatoAgentService "
            f"--es action run --es chat_id {shlex.quote(chat_id)} --es prompt {shlex.quote(prompt)}"
        )
        adb(serial, "shell", cmd)
        t0 = time.time()
        stream: list[dict] = []
        messages: list[dict] = []
        finished = False
        while time.time() - t0 < timeout_s:
            time.sleep(2.0)
            stream, messages = read_chat_stream_and_messages(serial, chat_id)
            if any(e.get("kind") in ("DONE", "ERROR", "ASK") for e in stream):
                finished = True
                break
        if not finished:
            adb(
                serial, "shell", "am", "start-service",
                "-n", f"{AATO_PKG}/page.sharath.aato.service.AatoAgentService",
                "--es", "action", "stop",
                check=False,
            )
            time.sleep(0.4)
            stream, messages = read_chat_stream_and_messages(serial, chat_id)
        raw_ev = adb(serial, "shell", f"run-as {HARNESS_PKG} cat files/harness_events.json", check=False).strip()
        try:
            evs_obj = json.loads(raw_ev) if raw_ev else []
        except json.JSONDecodeError:
            evs_obj = []
        if not isinstance(evs_obj, list):
            evs_obj = []
        ev_names = [e["event"] for e in evs_obj]
        # Pass full event dicts for search_input, event names for simpler checks
        ok = check_fn(evs_obj if mode == "search_input" else ev_names)
        if ok:
            passed += 1
        elapsed = time.time() - t0
        whispers = [e["title"] for e in stream if e.get("kind") == "WHISPER"]
        done_entry = next((e for e in reversed(stream) if e.get("kind") == "DONE"), None)
        records.append({
            "model": model,
            "effort": effort,
            "mode": mode,
            "passed": ok,
            "elapsed_s": round(elapsed, 2),
            "steps": len(whispers),
            "events": ev_names,
            "done_meta": done_entry.get("meta", "") if done_entry else "",
            "messages_count": len(messages),
        })
        print(f"[{'PASS' if ok else 'FAIL'}] {model} ({effort}) :: {mode} ({elapsed:.1f}s) | events={ev_names} | steps={len(whispers)} | meta={done_entry.get('meta', '') if done_entry else ''}")
        if not ok:
            for e in stream[-6:]:
                print(f"    [{e.get('kind')}] {e.get('title')} :: {str(e.get('body',''))[:110].replace(chr(10), ' ')}")
    return passed, total, records


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", default="emulator-5554")
    ap.add_argument("--provider", default="opencode-go")
    ap.add_argument("--models", default="muse-ember-1.1")
    ap.add_argument("--efforts", default="medium", help="Comma-separated reasoning efforts (off,low,medium,high).")
    ap.add_argument("--only", default="")
    ap.add_argument("--harness-dir", default="")
    ap.add_argument("--timeout", type=float, default=60.0)
    ap.add_argument("--json-out", default="")
    args = ap.parse_args()

    key = resolve_api_key(args.provider)
    models = [m.strip() for m in args.models.split(",") if m.strip()]
    efforts = [e.strip().lower() for e in args.efforts.split(",") if e.strip()]
    hdir = Path(args.harness_dir).resolve() if args.harness_dir else None
    tot_p = 0
    tot_n = 0
    all_records: list[dict] = []
    for m in models:
        for eff in efforts:
            p, n, recs = run_suite_for_model(args.serial, args.provider, key, m, effort=eff, only=args.only, harness_dir=hdir, timeout_s=args.timeout)
            tot_p += p
            tot_n += n
            all_records.extend(recs)
    if args.json_out:
        Path(args.json_out).write_text(json.dumps(all_records, indent=2), encoding="utf-8")
    print(f"\nLIVE LLM SUMMARY: {tot_p}/{tot_n} passed across models={models} efforts={efforts}")
    sys.exit(0 if tot_p == tot_n else 1)


if __name__ == "__main__":
    main()
