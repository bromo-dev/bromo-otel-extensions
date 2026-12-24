# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

import os
import subprocess
import sys
from importlib.metadata import version
from pathlib import Path


def test_requirements_selects_current_python_profile():
    result = subprocess.run(
        [sys.executable, "-m", "bromo_otel.autostart", "requirements"],
        capture_output=True,
        text=True,
        timeout=30,
    )

    assert result.returncode == 0, result.stderr
    profile = Path(result.stdout.strip())
    assert profile.name == f"requirements-{sys.version_info.major}.{sys.version_info.minor}.txt"
    assert "opentelemetry-distro==" in profile.read_text(encoding="utf-8")


def test_start_initializes_default_propagators_and_prefix():
    env = {key: value for key, value in os.environ.items() if not key.startswith(("OTEL_", "BROMO_OTEL_"))}
    env.update(OTEL_SERVICE_NAME="orders", OTEL_SERVICE_NAME_PREFIX="example")
    result = subprocess.run(
        [
            sys.executable,
            "-c",
            "from bromo_otel.autostart import start; start(); from bromo_otel.smoke import main; main()",
            "example-orders",
        ],
        env=env,
        capture_output=True,
        text=True,
        timeout=30,
    )

    assert result.returncode == 0, result.stderr
    package = "bromo-otel-python-extension"
    assert result.stderr.splitlines().count(f"{package} - version: {version(package)}") == 1
    assert result.stdout.strip() == "service.name=example-orders"
