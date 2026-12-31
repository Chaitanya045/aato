"""ECC-style tamper-evident execution capsule and offline verifiable receipt.

Mirrors `affaan-m/ECC`'s `scripts/lib/eval-harness/{canonical,capsule,receipt}.js`:
- Append-only NDJSON journal where each entry links to the previous entry's SHA-256 hash.
- Effect-class tagging (`SE0`..`SE4`) and lineage tagging (`plan`, `attempt`, `strategy`, `environment`, `gate`).
- Deterministic canonical JSON hashing, tamper detection with exact failing index, and verifiable receipts.
"""

from __future__ import annotations

import hashlib
import json
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

CAPSULE_SCHEMA = "ecc.aato-capsule/v1"
RECEIPT_SCHEMA = "ecc.aato-receipt/v1"
GENESIS_HASH = "0" * 64
VALID_LINEAGES = frozenset({"plan", "attempt", "strategy", "environment", "gate"})
VALID_EFFECT_CLASSES = frozenset({"SE0", "SE1", "SE2", "SE3", "SE4"})


def canonical_json(value: Any) -> str:
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def hash_value(value: Any) -> str:
    return sha256_text(canonical_json(value))


class ExecutionCapsule:
    """Append-only SHA-256 hash-chained journal for ECC optimization runs."""

    def __init__(self, capsule_dir: Path, *, task_family: str, harness_version: str = "ecc-aato/1"):
        self.dir = Path(capsule_dir).resolve()
        self.dir.mkdir(parents=True, exist_ok=True)
        self.meta_path = self.dir / "capsule.json"
        self.journal_path = self.dir / "journal.ndjson"
        self.projection_path = self.dir / "projection.json"
        self.task_family = task_family
        self.harness_version = harness_version

        self._seq = 0
        self._last_hash = GENESIS_HASH

        if self.meta_path.is_file() and self.journal_path.is_file():
            self._hydrate_tail()
        else:
            meta = {
                "schema": CAPSULE_SCHEMA,
                "harness_version": harness_version,
                "task_family": task_family,
                "created_at": datetime.now(timezone.utc).isoformat(),
            }
            self.meta_path.write_text(canonical_json(meta) + "\n", encoding="utf-8")
            self.journal_path.write_text("", encoding="utf-8")

    def _hydrate_tail(self) -> None:
        raw = self.journal_path.read_text(encoding="utf-8")
        lines = [line for line in raw.splitlines() if line.strip()]
        self._seq = len(lines)
        if lines:
            last = json.loads(lines[-1])
            self._last_hash = str(last["entry_hash"])

    def append(
        self,
        lineage: str,
        event: str,
        payload: dict[str, Any],
        *,
        effect_class: str = "SE1",
    ) -> dict[str, Any]:
        if lineage not in VALID_LINEAGES:
            raise ValueError(f"Invalid capsule lineage: {lineage}")
        if effect_class not in VALID_EFFECT_CLASSES:
            raise ValueError(f"Invalid effect class: {effect_class}")

        body = {
            "seq": self._seq,
            "prev_hash": self._last_hash,
            "timestamp": datetime.now(timezone.utc).isoformat(),
            "lineage": lineage,
            "effect_class": effect_class,
            "event": event,
            "payload": payload,
        }
        entry_hash = hash_value(body)
        entry = {**body, "entry_hash": entry_hash}
        with self.journal_path.open("a", encoding="utf-8") as fh:
            fh.write(canonical_json(entry) + "\n")
        self._seq += 1
        self._last_hash = entry_hash
        return entry

    def write_projection(self) -> dict[str, Any]:
        ver = verify_capsule(self.dir)
        if not ver["ok"]:
            raise RuntimeError(f"Refusing to project invalid capsule: {ver}")
        meta = json.loads(self.meta_path.read_text(encoding="utf-8"))
        entries = [
            json.loads(line)
            for line in self.journal_path.read_text(encoding="utf-8").splitlines()
            if line.strip()
        ]
        by_lineage: dict[str, int] = {}
        for e in entries:
            by_lineage[e["lineage"]] = by_lineage.get(e["lineage"], 0) + 1
        projection = {
            "schema": CAPSULE_SCHEMA,
            "task_family": meta["task_family"],
            "harness_version": meta["harness_version"],
            "entry_count": ver["entry_count"],
            "root_hash": ver["root_hash"],
            "lineage_counts": by_lineage,
        }
        projection["projection_hash"] = hash_value(projection)
        self.projection_path.write_text(canonical_json(projection) + "\n", encoding="utf-8")
        return projection


def verify_capsule(capsule_dir: Path) -> dict[str, Any]:
    root = Path(capsule_dir).resolve()
    meta_path = root / "capsule.json"
    journal_path = root / "journal.ndjson"
    if not meta_path.is_file() or not journal_path.is_file():
        return {"ok": False, "code": "capsule.missing_files", "failed_at": -1, "root_hash": ""}

    try:
        raw = journal_path.read_bytes().decode("utf-8")
    except UnicodeDecodeError:
        return {"ok": False, "code": "capsule.invalid_utf8", "failed_at": -1, "root_hash": ""}

    if raw and not raw.endswith("\n"):
        return {"ok": False, "code": "capsule.truncated_tail", "failed_at": len(raw.splitlines()) - 1, "root_hash": ""}

    prev = GENESIS_HASH
    lines = [line for line in raw.splitlines() if line]
    for idx, line in enumerate(lines):
        try:
            entry = json.loads(line)
        except json.JSONDecodeError:
            return {"ok": False, "code": "capsule.invalid_entry", "failed_at": idx, "root_hash": prev}

        if not isinstance(entry, dict) or "entry_hash" not in entry:
            return {"ok": False, "code": "capsule.invalid_entry", "failed_at": idx, "root_hash": prev}
        if entry.get("seq") != idx:
            return {"ok": False, "code": "capsule.reordered", "failed_at": idx, "root_hash": prev}
        if entry.get("prev_hash") != prev:
            return {"ok": False, "code": "capsule.broken_link", "failed_at": idx, "root_hash": prev}

        claimed_hash = str(entry["entry_hash"])
        body = {k: v for k, v in entry.items() if k != "entry_hash"}
        computed_hash = hash_value(body)
        if claimed_hash != computed_hash:
            return {"ok": False, "code": "capsule.hash_mismatch", "failed_at": idx, "root_hash": prev}
        prev = claimed_hash

    return {
        "ok": True,
        "code": "capsule.ok",
        "failed_at": None,
        "entry_count": len(lines),
        "root_hash": prev,
    }


def build_receipt(
    capsule_dir: Path,
    *,
    winning_harness_fp: str,
    gate_passed: bool,
    summary: dict[str, Any],
) -> dict[str, Any]:
    ver = verify_capsule(capsule_dir)
    if not ver["ok"]:
        raise RuntimeError(f"Cannot build receipt for invalid capsule: {ver}")
    body = {
        "schema": RECEIPT_SCHEMA,
        "capsule_root_hash": ver["root_hash"],
        "capsule_entry_count": ver["entry_count"],
        "winning_harness_fp": winning_harness_fp,
        "gate_passed": bool(gate_passed),
        "summary_hash": hash_value(summary),
    }
    return {**body, "receipt_hash": hash_value(body)}


def verify_receipt(receipt: dict[str, Any], capsule_dir: Path) -> dict[str, Any]:
    ver = verify_capsule(capsule_dir)
    if not ver["ok"]:
        return {"ok": False, "code": ver["code"], "detail": "capsule verification failed"}
    claimed = str(receipt.get("receipt_hash", ""))
    body = {k: v for k, v in receipt.items() if k != "receipt_hash"}
    if hash_value(body) != claimed:
        return {"ok": False, "code": "receipt.hash_mismatch", "detail": "receipt contents tampered"}
    if receipt.get("capsule_root_hash") != ver["root_hash"]:
        return {"ok": False, "code": "receipt.root_mismatch", "detail": "capsule root hash does not match receipt"}
    if receipt.get("capsule_entry_count") != ver["entry_count"]:
        return {"ok": False, "code": "receipt.count_mismatch", "detail": "capsule entry count does not match receipt"}
    return {"ok": True, "code": "receipt.ok", "detail": "capsule and receipt verified"}
