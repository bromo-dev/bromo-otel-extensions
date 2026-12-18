# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

"""RocketMQ HTTP SDK tracing and a context manager for message handlers."""

from contextlib import contextmanager
from copy import copy
from functools import partial
from threading import Lock
from time import time_ns
from urllib.parse import urlsplit
from weakref import WeakKeyDictionary

from opentelemetry import context, trace
from opentelemetry.instrumentation.instrumentor import BaseInstrumentor
from opentelemetry.instrumentation.utils import is_instrumentation_enabled, unwrap
from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator
from wrapt import wrap_function_wrapper

from bromo_otel import _report_version
from bromo_otel.baggage import BromoBaggagePropagator
from bromo_otel.requestid import HEADER as REQUEST_ID_HEADER, XRequestIdPropagator

_TRACE_CONTEXT = TraceContextTextMapPropagator()
_BAGGAGE = BromoBaggagePropagator()
_REQUEST_ID = XRequestIdPropagator()
_PROPAGATION_PROPERTIES = ("traceparent", "tracestate", "baggage")
_MESSAGE_TAG = "rocketmq.message.tag"
_ACTIVE_RECORD = context.create_key("bromo_aliyun_mq_record")
# A handler may run on another thread long after the poll ends. Keep only
# the access point, never a strong reference to the message or SDK client.
_RECORD_ENDPOINTS = WeakKeyDictionary()
_ENDPOINT_LOCK = Lock()


def _attributes(operation, *, topic=None, group=None, namespace=None, transactional=False):
    attributes = {
        "messaging.system.name": "rocketmq",
        "messaging.operation.name": operation,
        "messaging.operation.type": operation,
        # Legacy ONS conventions used by older topology processors.
        "messaging.system": "rocketmq",
        "messaging.operation": "publish" if operation == "send" else operation,
    }
    if topic:
        attributes["messaging.destination.name"] = topic
    if group:
        attributes["messaging.consumer.group.name"] = group
    if namespace:
        attributes["rocketmq.namespace"] = namespace
    if transactional:
        attributes["rocketmq.message.type"] = "transaction"
    return attributes


def _message_context(record):
    return _TRACE_CONTEXT.extract(record.properties or {})


def _broker_attributes(client):
    host = getattr(client, "host", None)
    if not isinstance(host, str) or not host:
        return {}
    try:
        # MQClient strips the scheme and stores it separately.
        endpoint = urlsplit(host if "://" in host else f"//{host}")
        address, port = endpoint.hostname, endpoint.port
    except ValueError:
        return {}
    if not address or endpoint.scheme not in ("", "http", "https"):
        return {}
    if port is None:
        secure = endpoint.scheme == "https" if endpoint.scheme else getattr(client, "is_https", False)
        port = 443 if secure else 80
    return {
        "server.address": address,
        "server.port": port,
        "net.peer.name": address,
        "net.peer.port": port,
    }


def _record_endpoint(record):
    try:
        with _ENDPOINT_LOCK:
            return _RECORD_ENDPOINTS.get(record, {})
    except TypeError:
        # Manual callers can supply unhashable or non-weak-referenceable records.
        return {}


@contextmanager
def process_record(record, *, topic=None, consumer_group=None, namespace=None, transactional=False, tracer=None):
    """Make a single message's Process span current for the duration of its handler."""
    if not is_instrumentation_enabled() or context.get_value(_ACTIVE_RECORD) is record:
        yield trace.get_current_span()
        return

    tracer = tracer if tracer is not None else trace.get_tracer(__name__)
    parent = _message_context(record)
    remote = trace.get_current_span(parent).get_span_context()
    ambient = trace.get_current_span().get_span_context()
    links = [trace.Link(ambient)] if remote.is_valid and ambient.is_valid and ambient != remote else []
    attributes = _attributes(
        "process", topic=topic, group=consumer_group, namespace=namespace, transactional=transactional
    )
    attributes.update(_record_endpoint(record))
    if record.message_id:
        attributes["messaging.message.id"] = record.message_id
    if record.message_tag:
        attributes[_MESSAGE_TAG] = record.message_tag
    properties = record.properties or {}
    message_context = _BAGGAGE.extract(properties, parent if remote.is_valid else context.get_current())
    if REQUEST_ID_HEADER in properties:
        message_context = _REQUEST_ID.extract(properties, message_context)
    token = context.attach(context.set_value(_ACTIVE_RECORD, record, message_context))
    try:
        with tracer.start_as_current_span(
            f"process {topic}" if topic else "process",
            kind=trace.SpanKind.CONSUMER,
            attributes=attributes,
            links=links,
        ) as span:
            yield span
    finally:
        context.detach(token)


def _inject_message(message, accepts_property):
    carrier = {}
    _TRACE_CONTEXT.inject(carrier)
    _BAGGAGE.inject(carrier)
    _REQUEST_ID.inject(carrier)
    # The SDK rejects some characters that W3C baggage allows in keys.
    baggage_members = carrier.pop("baggage", "").split(",")
    accepted_baggage = ",".join(member for member in baggage_members if member and accepts_property(member))
    if accepted_baggage:
        carrier["baggage"] = accepted_baggage
    if not carrier:
        return message

    # The HTTP SDK uses ':' and '|' as separators. A tracestate value may contain
    # characters that the SDK rejects. Preserve traceparent in that case.
    outgoing = copy(message)
    outgoing.properties = {
        key: value for key, value in (message.properties or {}).items() if key not in _PROPAGATION_PROPERTIES
    }
    outgoing.properties.update({key: value for key, value in carrier.items() if accepts_property(value)})
    return outgoing


def _send(tracer, transaction_producer, accepts_property, wrapped, instance, args, kwargs):
    if not is_instrumentation_enabled():
        return wrapped(*args, **kwargs)

    topic = instance.topic_name
    attributes = _attributes(
        "send",
        topic=topic,
        namespace=instance.instance_id,
        transactional=isinstance(instance, transaction_producer),
    )
    attributes.update(_broker_attributes(instance.mq_client))
    message = args[0] if args else kwargs.get("message")
    tag = getattr(message, "message_tag", None)
    if tag:
        attributes[_MESSAGE_TAG] = tag
    with tracer.start_as_current_span(f"send {topic}", kind=trace.SpanKind.PRODUCER, attributes=attributes) as span:
        if args:
            args = (_inject_message(args[0], accepts_property), *args[1:])
        elif "message" in kwargs:
            kwargs = {**kwargs, "message": _inject_message(kwargs["message"], accepts_property)}
        response = wrapped(*args, **kwargs)
        if response.message_id:
            span.set_attribute("messaging.message.id", response.message_id)
        return response


def _receive(tracer, mq_error, transactional, wrapped, instance, args, kwargs):
    if not is_instrumentation_enabled():
        return wrapped(*args, **kwargs)

    # Defer span creation until we know whether the poll returned a message.
    start = time_ns()
    try:
        records = wrapped(*args, **kwargs)
    except Exception as error:
        if not (isinstance(error, mq_error) and error.type == "MessageNotExist"):
            _record_receive(tracer, instance, transactional, start, error=error)
        raise
    if records:
        _record_receive(tracer, instance, transactional, start, records=records)
    return records


def _record_receive(tracer, instance, transactional, start, *, records=(), error=None):
    topic = instance.topic_name
    attributes = _attributes(
        "receive",
        topic=topic,
        group=instance.group_id if transactional else instance.consumer,
        namespace=instance.instance_id,
        transactional=transactional,
    )
    endpoint = _broker_attributes(instance.mq_client)
    attributes.update(endpoint)
    with tracer.start_as_current_span(
        f"receive {topic}",
        kind=trace.SpanKind.CLIENT,
        start_time=start,
        attributes=attributes,
        record_exception=False,
        set_status_on_exception=False,
    ) as span:
        if error is not None:
            span.set_attribute("error.type", type(error).__name__)
            span.set_status(trace.StatusCode.ERROR)
            span.record_exception(error)
            return

        # A process span can be sampled even when the receive span was dropped.
        if endpoint:
            with _ENDPOINT_LOCK:
                for record in records:
                    try:
                        _RECORD_ENDPOINTS[record] = endpoint
                    except TypeError:
                        continue
        span.set_attribute("messaging.batch.message_count", len(records))
        if span.is_recording():
            tags = {record.message_tag for record in records}
            if len(tags) == 1 and (tag := next(iter(tags))):
                span.set_attribute(_MESSAGE_TAG, tag)
            for record in records:
                source = trace.get_current_span(_message_context(record)).get_span_context()
                if source.is_valid:
                    link_attributes = {}
                    if record.message_id:
                        link_attributes["messaging.message.id"] = record.message_id
                    if record.message_tag:
                        link_attributes[_MESSAGE_TAG] = record.message_tag
                    span.add_link(source, link_attributes)


class AliyunMqHttpInstrumentor(BaseInstrumentor):
    def instrumentation_dependencies(self):
        return ("mq-http-sdk>=1.0.3,<2",)

    def _instrument(self, **kwargs):
        from mq_http_sdk.mq_consumer import MQConsumer
        from mq_http_sdk.mq_exception import MQExceptionBase
        from mq_http_sdk.mq_producer import MQProducer, MQTransProducer
        from mq_http_sdk.mq_tool import MQUtils

        _report_version()
        tracer = trace.get_tracer(__name__, tracer_provider=kwargs.get("tracer_provider"))
        wrap_function_wrapper(
            MQProducer, "publish_message", partial(_send, tracer, MQTransProducer, MQUtils.check_property)
        )
        receive = partial(_receive, tracer, MQExceptionBase, False)
        wrap_function_wrapper(MQConsumer, "consume_message", receive)
        wrap_function_wrapper(MQConsumer, "consume_message_orderly", receive)
        wrap_function_wrapper(
            MQTransProducer, "consume_half_message", partial(_receive, tracer, MQExceptionBase, True)
        )

    def _uninstrument(self, **kwargs):
        from mq_http_sdk.mq_consumer import MQConsumer
        from mq_http_sdk.mq_producer import MQProducer, MQTransProducer

        unwrap(MQProducer, "publish_message")
        unwrap(MQConsumer, "consume_message")
        unwrap(MQConsumer, "consume_message_orderly")
        unwrap(MQTransProducer, "consume_half_message")
