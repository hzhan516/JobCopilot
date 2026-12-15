"""Log records must reach the stream that matches their severity."""

import subprocess
import sys
from pathlib import Path

SERVICE_ROOT = Path(__file__).resolve().parents[1]

# A fresh interpreter, because logging configuration is process-wide.
SCRIPT = """
import logging, logging.config
from uvicorn.config import LOGGING_CONFIG
logging.config.dictConfig(LOGGING_CONFIG)
from app.logging_setup import configure_logging
configure_logging("INFO")
for name in ("app.module", "uvicorn.error", "LiteLLM"):
    logger = logging.getLogger(name)
    logger.setLevel(logging.INFO)
    logger.info("info-from-%s", name)
    logger.warning("warning-from-%s", name)
    logger.error("error-from-%s", name)
"""


def test_only_warnings_and_errors_reach_standard_error() -> None:
    result = subprocess.run(
        [sys.executable, "-c", SCRIPT],
        cwd=SERVICE_ROOT,
        capture_output=True,
        text=True,
        timeout=60,
        check=True,
    )

    for name in ("app.module", "uvicorn.error", "LiteLLM"):
        assert result.stdout.count(f"info-from-{name}") == 1
        assert f"warning-from-{name}" not in result.stdout
        assert result.stderr.count(f"warning-from-{name}") == 1
        assert result.stderr.count(f"error-from-{name}") == 1
    assert "info-from" not in result.stderr
