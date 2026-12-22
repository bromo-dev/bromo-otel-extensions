# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

"""Keeps trace headers off HTTP calls to hosts outside the service, such as partners that sign or validate requests.

The same filter as the Java extension's ``dev.bromo.otel.hostfilter``, configured the same way (SPEC.md §3):

* ``BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS``: deny list, these hosts get no trace headers, every other host does;
* ``BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS``: allow list, only these hosts get them;
* both: only the internal hosts, minus the excluded ones; neither: every host.

How: the HTTP client instrumentations (requests, urllib, urllib3, httpx, aiohttp-client) start the call's CLIENT span,
with the target in its attributes, and make it current before they inject. The filter wraps the global propagator and,
at inject time, reads the target host from that span: for a host that must not receive trace headers it writes nothing,
no ``traceparent``, ``tracestate`` or ``x-request-id``. The client span is still recorded; extraction is unchanged.

The host is read from the span's attributes, so the span must be recording. One the sampler drops is not, whether by a
sampling ratio or because the caller's ``traceparent`` says "not sampled". So with a list set, the filter also wraps the
tracer provider's sampler, and an HTTP client span it would drop is recorded without being sampled (``RECORD_ONLY``): it
is not exported, and the headers sent still say "not sampled".

A span that is not recording all the same (a tracer obtained before the filter was installed, a provider other than the
SDK's) gives no host: the call then counts as one to an unknown host, which gets trace headers only without an allow
list (SPEC.md §3).

Loaded as an OpenTelemetry instrumentor (entry point ``bromo_hostfilter``), so auto-instrumentation installs it; without
either list it changes nothing. The sampler is wrapped earlier, by a hook that runs before every instrumentor (entry
point group ``opentelemetry_pre_instrument``), because a tracer keeps the sampler its provider had when it was made.
In code, call ``HostFilterInstrumentor().instrument()`` before the HTTP client instrumentors.
"""

import logging
import os
import typing
from urllib.parse import urlsplit

from opentelemetry import propagate, trace
from opentelemetry.context import Context
from opentelemetry.instrumentation.instrumentor import BaseInstrumentor
from opentelemetry.propagators.textmap import (
    CarrierT,
    Getter,
    Setter,
    TextMapPropagator,
    default_getter,
    default_setter,
)
from opentelemetry.trace import SpanKind

from bromo_otel import _report_version

EXCLUDED_HOSTS = "BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS"
INTERNAL_HOSTS = "BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS"

_LOG = logging.getLogger(__name__)

# Where HTTP client spans keep the target: the stable semantic conventions first, then the older ones.
_HOST_ATTRIBUTES = ("server.address", "net.peer.name")
_URL_ATTRIBUTES = ("url.full", "http.url")
_METHOD_ATTRIBUTES = ("http.request.method", "http.method")


def normalize_host(value: str) -> str:
    """Lower case, without scheme, path, port, IPv6 brackets or a trailing dot."""
    host = value.strip().lower()
    scheme = host.find("://")
    if scheme >= 0:
        host = host[scheme + 3 :]
    ends = [i for i in (host.find("/"), host.find("?"), host.find("#")) if i >= 0]
    if ends:
        host = host[: min(ends)]
    if host.startswith("["):
        end = host.find("]")
        host = host[1:end] if end > 0 else host[1:]
    elif host.count(":") == 1:
        host = host[: host.index(":")]
    return host.rstrip(".")


def _normalize(patterns: typing.Optional[typing.Iterable[str]]) -> typing.List[str]:
    result: typing.List[str] = []
    for pattern in patterns or ():
        if pattern is None:
            continue
        name = normalize_host(pattern)
        if name and name not in result:
            result.append(name)
    return result


def _matches_any(patterns: typing.Sequence[str], host: str) -> bool:
    for pattern in patterns:
        if pattern == "*" or (host.endswith(pattern[1:]) if pattern.startswith("*.") else host == pattern):
            return True
    return False


class HostPolicy:
    """Which hosts an outbound HTTP call may carry trace headers to. The rules: SPEC.md §3."""

    def __init__(self, internal: typing.Iterable[str] = (), excluded: typing.Iterable[str] = ()) -> None:
        self.internal = _normalize(internal)
        self.excluded = _normalize(excluded)

    @classmethod
    def from_env(cls, environ: typing.Optional[typing.Mapping[str, str]] = None) -> "HostPolicy":
        environ = os.environ if environ is None else environ
        return cls(_split(environ.get(INTERNAL_HOSTS)), _split(environ.get(EXCLUDED_HOSTS)))

    def allows_all(self) -> bool:
        """Whether nothing is filtered."""
        return not self.internal and not self.excluded

    def propagates_to(self, host: typing.Optional[str]) -> bool:
        """Whether a call to ``host`` may carry trace headers. An unknown host counts as internal only without an
        allow list."""
        if self.allows_all():
            return True
        name = normalize_host(host) if host else ""
        if not name:
            return not self.internal
        if _matches_any(self.excluded, name):
            return False
        return not self.internal or _matches_any(self.internal, name)

    def __repr__(self) -> str:
        if self.allows_all():
            return "all hosts"
        if not self.internal:
            return f"all hosts except {self.excluded}"
        return f"only {self.internal}" + (f", except {self.excluded}" if self.excluded else "")


def _split(value: typing.Optional[str]) -> typing.List[str]:
    return [part for part in (value or "").split(",") if part.strip()]


class _Unknown:
    """The target of a call made under a span that is not recording: an HTTP call to an unknown host, maybe."""


_UNKNOWN = _Unknown()


def _http_client_target(span: trace.Span) -> typing.Union[None, str, _Unknown]:
    """The host of the HTTP client call ``span`` stands for; ``None`` when it is no HTTP client call (nothing to
    filter); ``_UNKNOWN`` when the span does not say."""
    if not span.is_recording():
        return _UNKNOWN if span.get_span_context().is_valid else None
    if getattr(span, "kind", None) is not SpanKind.CLIENT:
        return None
    attributes = getattr(span, "attributes", None) or {}
    if not any(key in attributes for key in _METHOD_ATTRIBUTES):
        return None
    for key in _HOST_ATTRIBUTES:
        value = attributes.get(key)
        if isinstance(value, str) and value:
            return value
    for key in _URL_ATTRIBUTES:
        value = attributes.get(key)
        if isinstance(value, str) and value:
            try:
                return urlsplit(value).hostname or _UNKNOWN
            except ValueError:
                return _UNKNOWN
    return _UNKNOWN


class HostFilteringPropagator(TextMapPropagator):
    """The configured propagators, writing nothing on an HTTP client call to a host the policy keeps trace headers
    from; extraction is unchanged."""

    def __init__(self, delegate: TextMapPropagator, policy: HostPolicy) -> None:
        self.delegate = delegate
        self.policy = policy

    def extract(
        self,
        carrier: CarrierT,
        context: typing.Optional[Context] = None,
        getter: Getter[CarrierT] = default_getter,
    ) -> Context:
        return self.delegate.extract(carrier, context, getter)

    def inject(
        self,
        carrier: CarrierT,
        context: typing.Optional[Context] = None,
        setter: Setter[CarrierT] = default_setter,
    ) -> None:
        try:
            target = _http_client_target(trace.get_current_span(context))
            if target is not None and not self.policy.propagates_to(None if target is _UNKNOWN else target):
                return
        except Exception:  # noqa: BLE001 - when in doubt, propagate as without the filter
            pass
        self.delegate.inject(carrier, context, setter)

    @property
    def fields(self) -> typing.Set[str]:
        return self.delegate.fields

    def __repr__(self) -> str:
        return f"HostFilteringPropagator({self.delegate!r}, {self.policy!r})"


class _RecordHttpClientCalls:
    """The provider's sampler, except that an HTTP client span it drops is recorded, still not sampled."""

    def __init__(self, delegate: typing.Any) -> None:
        self.delegate = delegate

    def should_sample(
        self,
        parent_context: typing.Optional[Context],
        trace_id: int,
        name: str,
        kind: typing.Optional[SpanKind] = None,
        attributes: typing.Any = None,
        *args: typing.Any,
        **kwargs: typing.Any,
    ) -> typing.Any:
        # The SDK is there, since its provider calls this; the package itself depends on the API only.
        from opentelemetry.sdk.trace.sampling import Decision, SamplingResult

        result = self.delegate.should_sample(parent_context, trace_id, name, kind, attributes, *args, **kwargs)
        if result.decision is not Decision.DROP or kind is not SpanKind.CLIENT:
            return result
        if not any(key in (attributes or {}) for key in _METHOD_ATTRIBUTES):
            return result
        # A sampler that drops a span leaves its attributes out of the result.
        return SamplingResult(Decision.RECORD_ONLY, {**attributes, **result.attributes}, result.trace_state)

    def get_description(self) -> str:
        return self.delegate.get_description()


def _record_http_client_calls() -> None:
    provider: typing.Any = trace.get_tracer_provider()
    sampler = getattr(provider, "sampler", None)
    if sampler is not None and not isinstance(sampler, _RecordHttpClientCalls):
        provider.sampler = _RecordHttpClientCalls(sampler)


def pre_instrument() -> None:
    """Run by auto-instrumentation before any instrumentor, and so before any of them has its tracer."""
    disabled = [name.strip() for name in os.environ.get("OTEL_PYTHON_DISABLED_INSTRUMENTATIONS", "").split(",")]
    if "bromo_hostfilter" in disabled or "*" in disabled:
        return
    try:
        if not HostPolicy.from_env().allows_all():
            _record_http_client_calls()
    except Exception:  # noqa: BLE001 - a failure here would stop all of auto-instrumentation
        _LOG.warning("bromo-otel-python-extension: calls that are not sampled are not filtered by host", exc_info=True)


class HostFilterInstrumentor(BaseInstrumentor):
    """Wraps the global propagator in :class:`HostFilteringPropagator` when either host list is set. Disable it like
    any instrumentation: ``OTEL_PYTHON_DISABLED_INSTRUMENTATIONS=bromo_hostfilter``."""

    _previous: typing.Optional[TextMapPropagator] = None

    def instrumentation_dependencies(self) -> typing.Collection[str]:
        return []

    def _instrument(self, **kwargs: typing.Any) -> None:
        _report_version()
        policy = kwargs.get("policy") or HostPolicy.from_env()
        if policy.allows_all():
            return
        _record_http_client_calls()  # done by pre_instrument already under auto-instrumentation
        current = propagate.get_global_textmap()
        HostFilterInstrumentor._previous = current
        propagate.set_global_textmap(HostFilteringPropagator(current, policy))
        _LOG.info("bromo-otel-python-extension: HTTP trace headers go to %r", policy)

    def _uninstrument(self, **kwargs: typing.Any) -> None:
        if HostFilterInstrumentor._previous is not None:
            propagate.set_global_textmap(HostFilterInstrumentor._previous)
            HostFilterInstrumentor._previous = None
        provider: typing.Any = trace.get_tracer_provider()
        sampler = getattr(provider, "sampler", None)
        if isinstance(sampler, _RecordHttpClientCalls):
            provider.sampler = sampler.delegate
