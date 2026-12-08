# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0
"""Start OpenTelemetry using the service name provided by the deployment."""

import argparse
import os
import sys
import sysconfig
from pathlib import Path


def configure_service_name():
    from opentelemetry.sdk.resources import SERVICE_NAME, OTELResourceDetector

    if not os.environ.get("OTEL_SERVICE_NAME", "").strip():
        os.environ.pop("OTEL_SERVICE_NAME", None)
        alias = os.environ.get("SERVICE_NAME", "").strip()
        if alias:
            os.environ["OTEL_SERVICE_NAME"] = alias

    prefix = os.environ.get("OTEL_SERVICE_NAME_PREFIX", "").strip()
    if not prefix:
        return

    name = OTELResourceDetector().detect().attributes.get(SERVICE_NAME)
    if name and name != "unknown_service" and not name.startswith(("unknown_service:", f"{prefix}-")):
        os.environ["OTEL_SERVICE_NAME"] = f"{prefix}-{name}"


def start():
    if os.environ.get("OTEL_SDK_DISABLED", "").strip().lower() == "true":
        return

    # Importing OpenTelemetry can initialize the global propagator.
    os.environ.setdefault("OTEL_PROPAGATORS", "tracecontext,xrequestid")
    os.environ.setdefault("OTEL_TRACES_EXPORTER", "none")
    os.environ.setdefault("OTEL_METRICS_EXPORTER", "none")
    os.environ.setdefault("OTEL_LOGS_EXPORTER", "none")
    os.environ.setdefault("OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf")

    try:
        from opentelemetry.instrumentation.auto_instrumentation import initialize

        configure_service_name()
        initialize()
    except Exception as error:
        print(f"OpenTelemetry auto-instrumentation not started: {error!r}", file=sys.stderr)


def main():
    parser = argparse.ArgumentParser(description="Prepare automatic OpenTelemetry startup for this interpreter.")
    parser.add_argument("action", choices=("requirements", "install"))
    args = parser.parse_args()

    if args.action == "requirements":
        version = ".".join(map(str, sys.version_info[:2]))
        requirements = Path(__file__).with_name("runtime_requirements") / f"requirements-{version}.txt"
        if not requirements.is_file():
            parser.error(f"no runtime requirements for Python {version}")
        print(requirements)
        return

    sitecustomize = Path(sysconfig.get_path("purelib")) / "sitecustomize.py"
    try:
        with sitecustomize.open("x", encoding="utf-8") as startup:
            startup.write("from bromo_otel.autostart import start\n\nstart()\n")
    except FileExistsError:
        parser.error(f"{sitecustomize} already exists")


if __name__ == "__main__":
    main()
