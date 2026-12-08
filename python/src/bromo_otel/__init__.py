# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

"""OpenTelemetry Python extension: the ``xrequestid`` propagator, the trace header filter by host, and the request_id /
trace_id / span_id log record fields. All register through entry points, so OpenTelemetry auto-instrumentation finds
them once the package is installed:

* ``OTEL_PROPAGATORS=tracecontext,xrequestid`` selects the propagator;
* the ``bromo_hostfilter`` instrumentor keeps trace headers off the hosts in ``BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS`` /
  ``BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS``, and changes nothing without them;
* the ``bromo_logfields`` instrumentor puts the fields on log records.

Either instrumentor is turned off like any other: ``OTEL_PYTHON_DISABLED_INSTRUMENTATIONS=bromo_hostfilter``.
"""

import sys
from functools import lru_cache
from importlib.metadata import PackageNotFoundError, version


@lru_cache(maxsize=1)
def _report_version() -> None:
    """Emit one startup line across the instrumentor entry points."""
    package = "bromo-otel-python-extension"
    try:
        installed_version = version(package)
    except PackageNotFoundError:
        installed_version = "unknown"
    print(f"{package} - version: {installed_version}", file=sys.stderr)
