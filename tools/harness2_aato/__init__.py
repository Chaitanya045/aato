"""Google Research Harness² integration for Aato on-device Android agent."""

from .substrate import AATO_SURFACE, AatoSubstrate
from .tasks import AATO_TASKS, AatoTask, tasks_by_domain

__all__ = ["AATO_SURFACE", "AatoSubstrate", "AATO_TASKS", "AatoTask", "tasks_by_domain"]
