# Security policy

## Reporting a vulnerability

Please do not open a public issue. Report it privately through GitHub:
**Security → Report a vulnerability** on
[bromo-dev/bromo-otel-extensions](https://github.com/bromo-dev/bromo-otel-extensions/security/advisories/new).

Include the affected component (Java or Python) and version, what an attacker can do, and how to reproduce it. We
aim to acknowledge a report within five working days and to agree on a disclosure date with you.

## Supported versions

Fixes go into the latest release of each component (`java/v*`, `python/v*`).

## Scope

The extensions run inside the instrumented application. Of particular interest: a received `x-request-id` reaching
logs or other systems unvalidated, trace headers reaching a host the filter should keep them from, and anything that
lets a request make a propagator fail for the others.
