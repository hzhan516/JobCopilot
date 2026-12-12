"""Process-wide logging: severity decides the stream, because collectors classify by stream."""

import logging
import sys

LOG_FORMAT = "%(asctime)s [%(levelname)s] %(name)s: %(message)s"

# These libraries attach their own handlers, which write every level to standard error.
_SELF_CONFIGURED_LOGGERS = (
    "uvicorn",
    "uvicorn.error",
    "LiteLLM",
    "LiteLLM Router",
    "LiteLLM Proxy",
)


def _is_routine(record: logging.LogRecord) -> bool:
    return record.levelno < logging.WARNING


def configure_logging(level: str) -> None:
    """Send records below WARNING to standard output and the rest to standard error."""
    routine = logging.StreamHandler(sys.stdout)
    routine.addFilter(_is_routine)
    problems = logging.StreamHandler(sys.stderr)
    problems.setLevel(logging.WARNING)
    logging.basicConfig(
        level=getattr(logging, level.upper(), logging.INFO),
        format=LOG_FORMAT,
        handlers=[routine, problems],
        force=True,
    )
    for name in _SELF_CONFIGURED_LOGGERS:
        logger = logging.getLogger(name)
        logger.handlers.clear()
        logger.propagate = True
