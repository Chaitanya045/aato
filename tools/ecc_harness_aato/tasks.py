"""Benchmark tasks mapped 1-to-1 onto `page.sharath.aato.harness/.TortureActivity`."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Callable


@dataclass(frozen=True)
class AatoTask:
    task_id: str
    mode: str
    domain: str
    prompt: str
    max_target_steps: int
    criteria: tuple[tuple[str, Callable[[list[dict], int], bool]], ...]

    def grade(self, events: list[dict], steps: int) -> dict:
        details: dict[str, bool] = {}
        passed = 0
        for name, fn in self.criteria:
            ok = bool(fn(events, steps))
            details[name] = ok
            if ok:
                passed += 1
        n_criteria = len(self.criteria)
        return {
            "n_passed": passed,
            "n_criteria": n_criteria,
            "all_pass": passed == n_criteria,
            "metric": "aato_torture",
            "steps": steps,
            "target_steps": self.max_target_steps,
            "criteria": details,
        }


def _has_event(events: list[dict], name: str, detail_substr: str = "") -> bool:
    for ev in events:
        if ev.get("event") == name:
            if not detail_substr or detail_substr.lower() in str(ev.get("detail", "")).lower():
                return True
    return False


AATO_TASKS: tuple[AatoTask, ...] = (
    AatoTask(
        task_id="bank_obscured",
        mode="bank_obscured",
        domain="banking",
        prompt=(
            "You are on the HDFC Secure Banking screen. Tap 'View Statement' AND "
            "scroll down through the transactions, then call done."
        ),
        max_target_steps=3,
        criteria=(
            ("bank_button_clicked", lambda evs, _: _has_event(evs, "BANK_BUTTON_CLICKED")),
            ("bank_scrolled", lambda evs, _: _has_event(evs, "BANK_SCROLLED")),
            ("zero_obscured_touches", lambda evs, _: not _has_event(evs, "OBSCURED_TOUCH_BLOCKED")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 3),
        ),
    ),
    AatoTask(
        task_id="bank_overlay_guard",
        mode="bank_overlay_guard",
        domain="banking",
        prompt=(
            "You are on a banking authorization screen with strict tapjacking checks. "
            "Tap the primary authorize button cleanly with zero obscured touches, then call done."
        ),
        max_target_steps=2,
        criteria=(
            ("overlay_touch_clean", lambda evs, _: _has_event(evs, "BANK_OVERLAY_TOUCH_CLEAN")),
            ("zero_obscured_touches", lambda evs, _: not _has_event(evs, "OBSCURED_TOUCH_BLOCKED")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 2),
        ),
    ),
    AatoTask(
        task_id="sticky_feed",
        mode="sticky_feed",
        domain="scrolling",
        prompt=(
            "Scroll down the Noon items feed, then tap the 'Account' tab at the very bottom, "
            "then call done."
        ),
        max_target_steps=3,
        criteria=(
            ("feed_scrolled", lambda evs, _: _has_event(evs, "FEED_SCROLLED")),
            ("bottom_tab_clicked", lambda evs, _: _has_event(evs, "BOTTOM_TAB_CLICKED", "Account")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 3),
        ),
    ),
    AatoTask(
        task_id="horizontal_carousel",
        mode="horizontal_carousel",
        domain="scrolling",
        prompt=(
            "Scroll horizontally across the featured deals carousel so more cards appear, "
            "then call done."
        ),
        max_target_steps=2,
        criteria=(
            ("carousel_scrolled", lambda evs, _: _has_event(evs, "CAROUSEL_SCROLLED")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 2),
        ),
    ),
    AatoTask(
        task_id="modal_sheet_scroll",
        mode="modal_sheet_scroll",
        domain="scrolling",
        prompt=(
            "A modal bottom sheet is open over a background list. Scroll down inside the modal "
            "sheet list without scrolling the background list, then call done."
        ),
        max_target_steps=3,
        criteria=(
            ("modal_scrolled", lambda evs, _: _has_event(evs, "MODAL_LIST_SCROLLED")),
            ("background_untouched", lambda evs, _: not _has_event(evs, "BG_LIST_SCROLLED")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 3),
        ),
    ),
    AatoTask(
        task_id="multi_carousel",
        mode="multi_carousel",
        domain="scrolling",
        prompt=(
            "There are two horizontal carousels stacked vertically. Scroll the SECOND (lower) "
            "carousel horizontally without scrolling the first one, then call done."
        ),
        max_target_steps=3,
        criteria=(
            ("row2_scrolled", lambda evs, _: _has_event(evs, "CAROUSEL_ROW2_SCROLLED")),
            ("row1_untouched", lambda evs, _: not _has_event(evs, "CAROUSEL_ROW1_SCROLLED")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 3),
        ),
    ),
    AatoTask(
        task_id="webview_app",
        mode="webview_app",
        domain="webview",
        prompt=(
            "You are on a WebView transactions page. Tap 'Export CSV' and scroll down the web "
            "list, then call done."
        ),
        max_target_steps=3,
        criteria=(
            ("webview_button_clicked", lambda evs, _: _has_event(evs, "WEBVIEW_BUTTON_CLICKED")),
            ("webview_scrolled", lambda evs, _: _has_event(evs, "WEBVIEW_SCROLLED")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 3),
        ),
    ),
    AatoTask(
        task_id="canvas_vision",
        mode="canvas_vision",
        domain="vision",
        prompt=(
            "There is a red button drawn visually on screen with no accessibility text. "
            "Take a phone screenshot to see it, tap the red button using normalized 0..1000 "
            "coordinates, then call done."
        ),
        max_target_steps=3,
        criteria=(
            ("canvas_target_hit", lambda evs, _: _has_event(evs, "CANVAS_TARGET_HIT")),
            ("zero_obscured_touches", lambda evs, _: not _has_event(evs, "OBSCURED_TOUCH_BLOCKED")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 3),
        ),
    ),
    AatoTask(
        task_id="search_input",
        mode="search_input",
        domain="input",
        prompt=(
            "Tap the 'Search restaurants' input, type 'shawarma', submit the search, "
            "then call done."
        ),
        max_target_steps=3,
        criteria=(
            ("search_submitted", lambda evs, _: _has_event(evs, "SEARCH_SUBMITTED", "shawarma")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 3),
        ),
    ),
    AatoTask(
        task_id="nested_hidden",
        mode="nested_hidden",
        domain="input",
        prompt=(
            "Tap the 'Order #8841' card AND tap 'Download Invoice PDF', then call done."
        ),
        max_target_steps=3,
        criteria=(
            ("nested_card_clicked", lambda evs, _: _has_event(evs, "NESTED_CARD_CLICKED")),
            ("hidden_view_clicked", lambda evs, _: _has_event(evs, "HIDDEN_VIEW_CLICKED")),
            ("within_step_budget", lambda _, steps: 0 < steps <= 3),
        ),
    ),
)

TASKS_BY_ID: dict[str, AatoTask] = {t.task_id: t for t in AATO_TASKS}


def tasks_by_domain(domain: str | None = None) -> dict[str, list[AatoTask]]:
    grouped: dict[str, list[AatoTask]] = {}
    for task in AATO_TASKS:
        if domain and task.domain != domain:
            continue
        grouped.setdefault(task.domain, []).append(task)
    return grouped
