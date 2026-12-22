# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

import json
import pathlib

import pytest
from opentelemetry import baggage, context, propagate, trace
from opentelemetry.context import Context
from opentelemetry.propagators.composite import CompositePropagator
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import SimpleSpanProcessor
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter
from opentelemetry.sdk.trace.sampling import ALWAYS_OFF, ALWAYS_ON, ParentBased
from opentelemetry.trace import SpanKind
from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator

from bromo_otel.hostfilter import (
    HostFilteringPropagator,
    HostFilterInstrumentor,
    HostPolicy,
)
from bromo_otel.requestid import XRequestIdPropagator

TESTDATA = pathlib.Path(__file__).resolve().parents[2] / "testdata"
DELEGATE = CompositePropagator([TraceContextTextMapPropagator(), XRequestIdPropagator()])
tracer = TracerProvider().get_tracer("test")


def shared_cases():
    cases = json.loads((TESTDATA / "host-policy.json").read_text(encoding="utf-8"))["cases"]
    return [pytest.param(c, id=c["name"]) for c in cases]


@pytest.mark.parametrize("case", shared_cases())
def test_shared_cases(case):
    policy = HostPolicy(case["internal"], case["excluded"])

    assert policy.internal == case["normalized"]["internal"]
    assert policy.excluded == case["normalized"]["excluded"]
    for host, expected in case["hosts"]:
        assert policy.propagates_to(host) is expected, host


def test_reads_both_lists_from_the_environment():
    policy = HostPolicy.from_env(
        {
            "BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS": "api.partner.example, *.bank.example",
            "BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS": "*.svc.cluster.local",
        }
    )

    assert policy.excluded == ["api.partner.example", "*.bank.example"]
    assert policy.internal == ["*.svc.cluster.local"]
    assert HostPolicy.from_env({}).allows_all()


def inject_within(span_kind, attributes, policy, sampler_on=True):
    """What a call made under a span of this kind and these attributes sends."""
    provider_tracer = tracer if sampler_on else TracerProvider(sampler=ALWAYS_OFF).get_tracer("test")
    propagator = HostFilteringPropagator(DELEGATE, policy)
    token = context.attach(baggage.set_baggage("request_id", "req-1"))
    try:
        with provider_tracer.start_as_current_span("call", kind=span_kind, attributes=attributes):
            sent = {}
            propagator.inject(sent)
            return sent
    finally:
        context.detach(token)


PARTNER = {"http.request.method": "POST", "server.address": "api.partner.example", "url.full": "https://api.partner.example/pay"}
INTERNAL = {"http.method": "GET", "http.url": "http://orders.svc.cluster.local:8080/v1/orders"}
DENY = HostPolicy(excluded=["api.partner.example"])
ALLOW = HostPolicy(internal=["*.svc.cluster.local"])


def test_a_call_to_an_excluded_host_carries_no_trace_headers():
    assert inject_within(SpanKind.CLIENT, PARTNER, DENY) == {}


def test_a_call_to_another_host_carries_them():
    sent = inject_within(SpanKind.CLIENT, INTERNAL, DENY)

    assert set(sent) == {"traceparent", "x-request-id"}
    assert sent["x-request-id"] == "req-1"


def test_the_host_comes_from_the_url_with_the_older_conventions():
    old_partner = {"http.method": "POST", "http.url": "https://API.partner.example:8443/pay"}

    assert inject_within(SpanKind.CLIENT, old_partner, DENY) == {}
    assert inject_within(SpanKind.CLIENT, INTERNAL, ALLOW) != {}
    assert inject_within(SpanKind.CLIENT, old_partner, ALLOW) == {}


def test_only_http_client_calls_are_filtered():
    everything_excluded = HostPolicy(excluded=["*"])

    assert inject_within(SpanKind.PRODUCER, {"messaging.system": "kafka"}, everything_excluded) != {}
    assert inject_within(SpanKind.SERVER, PARTNER, everything_excluded) != {}
    assert inject_within(SpanKind.CLIENT, {"rpc.system": "grpc", "server.address": "x"}, everything_excluded) != {}


def test_a_call_under_a_span_that_is_not_recording_counts_as_one_to_an_unknown_host():
    # Unknown host: trace headers without an allow list, none with one (SPEC.md §3).
    assert inject_within(SpanKind.CLIENT, PARTNER, DENY, sampler_on=False) != {}
    assert inject_within(SpanKind.CLIENT, INTERNAL, ALLOW, sampler_on=False) == {}


@pytest.mark.parametrize("sampler", [ALWAYS_OFF, ParentBased(ALWAYS_ON)], ids=["always_off", "unsampled_parent"])
def test_calls_that_are_not_sampled_are_filtered_by_their_host_too(monkeypatch, sampler):
    exporter = InMemorySpanExporter()
    provider = TracerProvider(sampler=sampler)
    provider.add_span_processor(SimpleSpanProcessor(exporter))
    monkeypatch.setattr(trace, "get_tracer_provider", lambda: provider)
    before = propagate.get_global_textmap()
    instrumentor = HostFilterInstrumentor()
    propagate.set_global_textmap(DELEGATE)
    unsampled = {"traceparent": "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-00", "x-request-id": "req-1"}
    try:
        instrumentor.instrument(policy=DENY)
        tracer = provider.get_tracer("test")
        token = context.attach(propagate.extract(unsampled))
        try:
            partner, internal = {}, {}
            with tracer.start_as_current_span("GET", kind=SpanKind.CLIENT, attributes=PARTNER):
                propagate.inject(partner)
            with tracer.start_as_current_span("GET", kind=SpanKind.CLIENT, attributes=INTERNAL):
                propagate.inject(internal)
            with tracer.start_as_current_span("SELECT", kind=SpanKind.CLIENT, attributes={"db.system": "x"}) as other:
                assert not other.is_recording()
        finally:
            context.detach(token)
    finally:
        instrumentor.uninstrument()
        propagate.set_global_textmap(before)

    assert partner == {}
    assert internal["x-request-id"] == "req-1"
    # Recorded to know the host, but still not sampled: downstream is told so, and nothing is exported.
    assert internal["traceparent"].startswith("00-4bf92f3577b34da6a3ce929d0e0e4736-")
    assert internal["traceparent"].endswith("-00")
    assert exporter.get_finished_spans() == ()
    assert provider.sampler is sampler


def test_extraction_is_unchanged():
    propagator = HostFilteringPropagator(DELEGATE, HostPolicy(excluded=["*"]))
    inbound = {"traceparent": "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "x-request-id": "req-9"}

    context = propagator.extract(inbound)

    assert trace.get_current_span(context).get_span_context().trace_id == 0x4BF92F3577B34DA6A3CE929D0E0E4736
    assert baggage.get_baggage("request_id", context) == "req-9"
    assert propagator.fields == DELEGATE.fields


def test_the_instrumentor_wraps_the_global_propagator_only_with_a_list():
    before = propagate.get_global_textmap()
    instrumentor = HostFilterInstrumentor()
    try:
        instrumentor.instrument(policy=HostPolicy())
        assert propagate.get_global_textmap() is before
        instrumentor.uninstrument()

        instrumentor.instrument(policy=DENY)
        wrapped = propagate.get_global_textmap()
        assert isinstance(wrapped, HostFilteringPropagator) and wrapped.delegate is before
    finally:
        instrumentor.uninstrument()
    assert propagate.get_global_textmap() is before


def test_never_raises():
    class Broken:
        def is_recording(self):
            raise RuntimeError

    propagator = HostFilteringPropagator(DELEGATE, DENY)
    context = trace.set_span_in_context(Broken(), Context())  # type: ignore[arg-type]

    propagator.inject({}, context)
