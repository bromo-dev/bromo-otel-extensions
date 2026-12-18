# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

import gc
import weakref
from concurrent.futures import ThreadPoolExecutor
from time import time_ns
from types import SimpleNamespace

import pytest
from mq_http_sdk.mq_client import MQClient
from mq_http_sdk.mq_consumer import MQConsumer, Message
from mq_http_sdk.mq_exception import MQServerException
from mq_http_sdk.mq_producer import MQProducer, MQTransProducer, TopicMessage
from mq_http_sdk.mq_request import ConsumeMessageResponseEntry
from mq_http_sdk.mq_tool import MQUtils
from opentelemetry import baggage, context, trace
from opentelemetry.instrumentation.utils import suppress_instrumentation
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import SimpleSpanProcessor
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter

from bromo_otel.aliyun_mq_http import AliyunMqHttpInstrumentor, process_record


class Transport:
    """Exercise SDK serialization and response handling with an in-memory transport."""

    def __init__(self):
        self.host = "broker.example:8080"
        self.entries = []
        self.acknowledgements = []

    def publish_message(self, request, response):
        entry = ConsumeMessageResponseEntry()
        entry.message_id = str(len(self.entries) + 1)
        entry.receipt_handle = f"ack-{entry.message_id}"
        entry.message_body = request.message_body
        entry.message_tag = request.message_tag
        entry.properties = request.properties
        self.entries.append(entry)
        response.message_id = entry.message_id
        response.receipt_handle = entry.receipt_handle

    def consume_message(self, request, response):
        response.message_list = self.entries

    def ack_message(self, request, response):
        self.acknowledgements.append((request.trans, request.receipt_handle_list))


@pytest.fixture
def telemetry():
    exporter = InMemorySpanExporter()
    provider = TracerProvider()
    provider.add_span_processor(SimpleSpanProcessor(exporter))
    instrumentor = AliyunMqHttpInstrumentor()
    instrumentor.instrument(tracer_provider=provider)
    try:
        yield provider.get_tracer(__name__), exporter
    finally:
        instrumentor.uninstrument()
        provider.shutdown()


@pytest.mark.parametrize("receive_method", ["consume_message", "consume_message_orderly", "consume_half_message"])
def test_rocketmq_trace_and_acknowledgements(telemetry, receive_method):
    tracer, exporter = telemetry
    transport = Transport()
    transactional = receive_method == "consume_half_message"
    if transactional:
        producer = consumer = MQTransProducer("instance", "orders", "workers", transport)
    else:
        producer = MQProducer("instance", "orders", transport)
        consumer = MQConsumer("instance", "orders", "workers", "", transport)

    # Each message comes from a different trace. Both traces must survive being fetched as one batch.
    tags = ("ready", "ready") if transactional else ("ready", "retry")
    for body, tag in zip(("first", "second"), tags):
        with tracer.start_as_current_span(body):
            message = TopicMessage(body, message_tag=tag)
            message.put_property("key", "preserved")
            producer.publish_message(message=message)
            assert message.properties == {"key": "preserved"}
    before = time_ns()
    messages = getattr(consumer, receive_method)(2, 1)
    after = time_ns()
    assert [record.message_body for record in messages] == ["first", "second"]

    for record in messages:
        with process_record(
            record, topic="orders", consumer_group="workers", namespace="instance",
            transactional=transactional, tracer=tracer,
        ):
            with tracer.start_as_current_span(f"handle {record.message_id}"):
                if transactional:
                    if record.message_id == "1":
                        consumer.commit(record.receipt_handle)
                    else:
                        consumer.rollback(record.receipt_handle)
        assert not trace.get_current_span().get_span_context().is_valid
    if not transactional:
        consumer.ack_message([record.receipt_handle for record in messages])
    assert transport.acknowledgements == (
        [("commit", ["ack-1"]), ("rollback", ["ack-2"])] if transactional else [("", ["ack-1", "ack-2"])]
    )

    spans = exporter.get_finished_spans()
    sends = [span for span in spans if span.kind is trace.SpanKind.PRODUCER]
    receive, = [span for span in spans if span.name == "receive orders"]
    processes = [span for span in spans if span.kind is trace.SpanKind.CONSUMER]
    children = [span for span in spans if span.name.startswith("handle ")]
    assert len(sends) == len(processes) == len(children) == 2
    assert receive.kind is trace.SpanKind.CLIENT
    assert before <= receive.start_time <= receive.end_time <= after
    assert receive.attributes["messaging.batch.message_count"] == 2
    assert receive.attributes["messaging.consumer.group.name"] == "workers"
    assert [link.context.span_id for link in receive.links] == [span.context.span_id for span in sends]
    assert [link.attributes["messaging.message.id"] for link in receive.links] == ["1", "2"]
    assert [link.attributes["rocketmq.message.tag"] for link in receive.links] == list(tags)
    assert [span.attributes["rocketmq.message.tag"] for span in sends] == list(tags)
    assert [span.attributes["rocketmq.message.tag"] for span in processes] == list(tags)
    assert receive.attributes.get("rocketmq.message.tag") == (tags[0] if transactional else None)
    for span in [*sends, receive, *processes]:
        assert span.attributes["server.address"] == "broker.example"
        assert span.attributes["server.port"] == 8080
        assert span.attributes["net.peer.name"] == span.attributes["server.address"]
        assert span.attributes["net.peer.port"] == span.attributes["server.port"]
        assert span.attributes["messaging.system"] == span.attributes["messaging.system.name"] == "rocketmq"
        operation = span.attributes["messaging.operation.type"]
        assert span.attributes["messaging.operation"] == ("publish" if operation == "send" else operation)
    assert [span.parent.span_id for span in processes] == [span.context.span_id for span in sends]
    assert [span.context.trace_id for span in processes] == [span.context.trace_id for span in sends]
    assert [span.parent.span_id for span in children] == [span.context.span_id for span in processes]
    assert all(span.attributes["messaging.system.name"] == "rocketmq" for span in [*sends, receive, *processes])
    if transactional:
        assert all(span.attributes["rocketmq.message.type"] == "transaction" for span in [*sends, receive, *processes])


@pytest.mark.parametrize(
    "endpoint,address,port",
    [
        ("broker.example", "broker.example", 80),
        ("[::1]:8081", "::1", 8081),
        ("[malformed", None, None),
        ("broker.example:invalid", None, None),
        ("https://user:pass@broker.example/path?query=value", "broker.example", 443),
    ],
)
def test_broker_attributes_preserve_send_without_a_tag(telemetry, endpoint, address, port):
    _, exporter = telemetry
    transport = Transport()
    transport.host = endpoint
    producer = MQProducer("instance", "orders", transport)
    assert producer.publish_message(TopicMessage("body")).message_id == "1"
    send, = exporter.get_finished_spans()
    assert send.attributes.get("server.address") == address
    assert send.attributes.get("server.port") == port
    assert send.attributes.get("net.peer.name") == address
    assert send.attributes.get("net.peer.port") == port
    assert "rocketmq.message.tag" not in send.attributes


@pytest.mark.parametrize("scheme,port", [("http", 80), ("https", 443), ("https", 8443)])
def test_sdk_endpoint_survives_receive_without_poll_sampling(telemetry, monkeypatch, scheme, port):
    tracer, exporter = telemetry
    # Use the SDK's own URL parsing without opening a network connection.
    monkeypatch.setattr("mq_http_sdk.mq_client.MQHttp", lambda *args, **kwargs: None)
    suffix = ":8443" if port == 8443 else ""
    client = MQClient(f"{scheme}://broker.example{suffix}/", "test", "test")
    transport = Transport()
    client.publish_message = transport.publish_message
    client.consume_message = transport.consume_message
    client.get_producer("instance", "orders").publish_message(TopicMessage("body"))
    instrumentor = AliyunMqHttpInstrumentor()
    instrumentor.uninstrument()
    instrumentor.instrument(tracer_provider=trace.NoOpTracerProvider())
    message, = client.get_consumer("instance", "orders", "workers", "").consume_message()
    with process_record(message, tracer=tracer):
        pass
    send, process = exporter.get_finished_spans()
    assert process.parent.span_id == send.context.span_id
    for span in (send, process):
        assert span.attributes["server.address"] == "broker.example"
        assert span.attributes["server.port"] == port


def test_process_uses_receiving_endpoint_per_record_without_mutating_messages(telemetry):
    tracer, _ = telemetry
    records = []
    for host in ("first.example:8080", "second.example:8081"):
        transport = Transport()
        transport.host = "publisher.example"
        MQProducer("instance", "orders", transport).publish_message(TopicMessage("body"))
        transport.host = host
        record, = MQConsumer("instance", "orders", "workers", "", transport).consume_message()
        assert set(vars(record)) == set(vars(Message()))
        assert set(record.properties) == {"traceparent"}
        records.append(record)

    def process(record):
        with process_record(record, tracer=tracer) as span:
            return span.attributes["server.address"], span.attributes["server.port"]

    with ThreadPoolExecutor(max_workers=2) as pool:
        assert list(pool.map(process, [*records, records[0]])) == [
            ("first.example", 8080), ("second.example", 8081), ("first.example", 8080)
        ]


def test_endpoint_does_not_retain_records_or_leak_to_manual_handlers(telemetry):
    tracer, _ = telemetry
    transport = Transport()
    MQProducer("instance", "orders", transport).publish_message(TopicMessage("body"))
    record, = MQConsumer("instance", "orders", "workers", "", transport).consume_message()
    reference = weakref.ref(record)
    manual = SimpleNamespace(**vars(record))
    del record
    gc.collect()
    assert reference() is None
    with process_record(manual, tracer=tracer) as span:
        assert "server.address" not in span.attributes
        assert "server.port" not in span.attributes


def test_invalid_tracestate_does_not_break_publish_or_mutate_retried_message(telemetry):
    tracer, _ = telemetry
    transport = Transport()
    producer = MQProducer("instance", "orders", transport)
    parent = trace.SpanContext(
        trace_id=1, span_id=2, is_remote=True, trace_flags=trace.TraceFlags(trace.TraceFlags.SAMPLED),
        trace_state=trace.TraceState([("vendor", "one:two")]),
    )
    message = TopicMessage("body")
    message.properties = {"tracestate": "stale=old", "key": "preserved"}
    producer.publish_message(message)  # The SDK receives a traced copy.
    first = MQUtils.string_to_map(transport.entries[0].properties)
    with tracer.start_as_current_span("incoming", context=trace.set_span_in_context(trace.NonRecordingSpan(parent))):
        producer.publish_message(message)
    second = MQUtils.string_to_map(transport.entries[1].properties)
    assert first["traceparent"] != second["traceparent"]
    assert second == {"key": "preserved", "traceparent": second["traceparent"]}
    assert message.properties == {"tracestate": "stale=old", "key": "preserved"}


def test_baggage_round_trip_is_scoped_to_the_message(telemetry):
    tracer, exporter = telemetry
    transport = Transport()
    producer = MQProducer("instance", "orders", transport)
    consumer = MQConsumer("instance", "orders", "workers", "", transport)
    outgoing = baggage.set_baggage("tenant", "region:west|test")
    outgoing = baggage.set_baggage("request_id", "local-id", outgoing)
    outgoing = baggage.set_baggage("unsupported|key", "skipped", outgoing)
    token = context.attach(outgoing)
    try:
        producer.publish_message(TopicMessage("traced body"))
    finally:
        context.detach(token)
    producer.publish_message(TopicMessage("other body"))

    first, second = consumer.consume_message()
    assert "tenant=region%3Awest%7Ctest" in first.properties["baggage"]
    assert "request_id" not in first.properties["baggage"]
    assert "unsupported" not in first.properties["baggage"]
    assert first.properties["x-request-id"] == "local-id"
    assert "baggage" not in second.properties
    assert "x-request-id" not in second.properties
    with process_record(first, tracer=tracer):
        assert baggage.get_baggage("tenant") == "region:west|test"
        assert baggage.get_baggage("request_id") == "local-id"
    with process_record(second, tracer=tracer):
        assert baggage.get_baggage("tenant") is None
        assert baggage.get_baggage("request_id") is None
    assert baggage.get_baggage("tenant") is None
    sent = [span for span in exporter.get_finished_spans() if span.kind is trace.SpanKind.PRODUCER]
    processed = [span for span in exporter.get_finished_spans() if span.kind is trace.SpanKind.CONSUMER]
    assert [span.parent.span_id for span in processed] == [span.context.span_id for span in sent]


def test_publish_preserves_explicit_request_id_without_an_ambient_one(telemetry):
    tracer, _ = telemetry
    transport = Transport()
    producer = MQProducer("instance", "orders", transport)
    consumer = MQConsumer("instance", "orders", "workers", "", transport)
    message = TopicMessage("orders")
    message.put_property("x-request-id", "explicit-id")
    producer.publish_message(message)
    received, = consumer.consume_message()
    assert received.properties["x-request-id"] == "explicit-id"
    with process_record(received, tracer=tracer):
        assert baggage.get_baggage("request_id") == "explicit-id"


def test_baggage_without_traceparent_keeps_ambient_parent(telemetry):
    tracer, _ = telemetry
    record = Message()
    record.properties = {"baggage": "tenant=west,request_id=untrusted"}
    with tracer.start_as_current_span("ambient") as ambient:
        with process_record(record, tracer=tracer) as span:
            assert span.parent == ambient.get_span_context()
            assert baggage.get_baggage("tenant") == "west"
            assert baggage.get_baggage("request_id") is None
        assert baggage.get_baggage("tenant") is None


def test_explicit_processing_reuses_an_active_span_for_the_same_record(telemetry):
    tracer, exporter = telemetry
    message = Message()
    with process_record(message, tracer=tracer) as first:
        with process_record(message, tracer=tracer) as second:
            assert second is first
    assert len(exporter.get_finished_spans()) == 1


@pytest.mark.parametrize("method", ["consume_message", "consume_message_orderly", "consume_half_message"])
@pytest.mark.parametrize("code", [None, "MessageNotExist", "ServiceUnavailable"])
def test_skip_empty_polls_and_preserve_real_errors(telemetry, method, code):
    tracer, exporter = telemetry
    error = MQServerException(code, "poll response", "test-req", "test-broker") if code else None

    class PollError(Transport):
        def consume_message(self, request, response):
            if error is not None:
                raise error
            super().consume_message(request, response)

    if method == "consume_half_message":
        consumer = MQTransProducer("instance", "orders", "workers", PollError())
    else:
        consumer = MQConsumer("instance", "orders", "workers", "", PollError())
    with tracer.start_as_current_span("parent") as parent:
        if error is not None:
            with pytest.raises(MQServerException) as caught:
                getattr(consumer, method)(1, 1)
            assert caught.value is error
        else:
            assert getattr(consumer, method)(1, 1) == []
        assert trace.get_current_span() is parent
        if code in (None, "MessageNotExist"):
            assert not exporter.get_finished_spans()
        else:
            receive, = exporter.get_finished_spans()
            assert receive.parent == parent.context
            assert receive.status.status_code is trace.StatusCode.ERROR
            assert receive.attributes["error.type"] == "MQServerException"
            assert receive.attributes["net.peer.port"] == 8080
            assert len(receive.events) == 1


def test_handler_failure_without_trace_header_inherits_ambient_and_restores_context(telemetry):
    tracer, exporter = telemetry
    record = Message()
    with tracer.start_as_current_span("ambient") as ambient:
        with pytest.raises(RuntimeError, match="application failure"):
            with process_record(record, tracer=tracer):
                raise RuntimeError("application failure")
        assert trace.get_current_span() is ambient
    process, parent = exporter.get_finished_spans()
    assert process.parent == parent.context
    assert process.status.status_code is trace.StatusCode.ERROR


def test_suppression_skips_sdk_and_handler_spans(telemetry):
    tracer, exporter = telemetry
    transport = Transport()
    producer = MQProducer("instance", "orders", transport)
    with suppress_instrumentation():
        producer.publish_message(TopicMessage("body"))
        with process_record(Message(), tracer=tracer):
            assert not trace.get_current_span().get_span_context().is_valid
    assert not transport.entries[0].properties
    assert not exporter.get_finished_spans()
