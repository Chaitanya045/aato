"""Standalone pure-stdlib ECC harness audit, eval-driven optimizer, and verifiable capsule for Aato."""

from .audit import MAX_LONG_TERM_MEMORY_CHARS, AuditCheck, AuditReport, TripwireHit, audit_harness_tree
from .capsule import ExecutionCapsule, build_receipt, verify_capsule, verify_receipt
from .observations import (
    RunObservation,
    append_observation,
    build_health_report,
    evaluate_promotion,
    pass_at_k,
    pass_pow_k,
    read_observations,
)
from .optimizer import EccHarnessOptimizer, MockEccProposer
from .proposer import BaseProposer, ChannelSpec, ClaudeCliProposer, OpenCodeCliProposer, ProposerError, Reply
from .runner import BASE_HARNESS_DIR, AatoBenchmarkAdapter, AatoBenchmarkRunner
from .substrate import AATO_PKG, AatoSubstrate, render_aato_trajectory
from .tasks import AATO_TASKS, TASKS_BY_ID, AatoTask, tasks_by_domain
from .tree import AATO_SURFACE, SurfaceSpec, fingerprint_tree, read_tree, validate_tree, write_tree

__all__ = [
    "AATO_PKG",
    "AATO_SURFACE",
    "AATO_TASKS",
    "AatoBenchmarkAdapter",
    "AatoBenchmarkRunner",
    "AatoSubstrate",
    "AatoTask",
    "AuditCheck",
    "AuditReport",
    "BASE_HARNESS_DIR",
    "BaseProposer",
    "ChannelSpec",
    "ClaudeCliProposer",
    "EccHarnessOptimizer",
    "ExecutionCapsule",
    "MAX_LONG_TERM_MEMORY_CHARS",
    "MockEccProposer",
    "OpenCodeCliProposer",
    "ProposerError",
    "Reply",
    "RunObservation",
    "SurfaceSpec",
    "TASKS_BY_ID",
    "TripwireHit",
    "append_observation",
    "audit_harness_tree",
    "build_health_report",
    "build_receipt",
    "evaluate_promotion",
    "fingerprint_tree",
    "pass_at_k",
    "pass_pow_k",
    "read_observations",
    "read_tree",
    "render_aato_trajectory",
    "tasks_by_domain",
    "validate_tree",
    "verify_capsule",
    "verify_receipt",
    "write_tree",
]
