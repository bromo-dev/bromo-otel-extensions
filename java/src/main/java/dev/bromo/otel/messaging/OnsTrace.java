/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.messaging;

import com.aliyun.openservices.ons.api.Message;
import com.aliyun.openservices.ons.api.OnExceptionContext;
import com.aliyun.openservices.ons.api.SendCallback;
import com.aliyun.openservices.ons.api.SendResult;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.MessageExt;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Injected into the SDK loader. No reference to an ONS class escapes into the agent's class loader. */
public final class OnsTrace implements SendCallback {
    private static final ContextKey<OnsTrace> CURRENT = ContextKey.named("bromo-ons");
    private static final PropertiesGetter GETTER = new PropertiesGetter();
    private static final TextMapPropagator PROPAGATOR = GlobalOpenTelemetry.getPropagators().getTextMapPropagator();

    private final Span span;
    private final Context context;
    private final Scope scope;
    private final SendCallback callback;
    private final boolean producer;
    private boolean converted;

    private static SpanBuilder builder(String topic, String operation, SpanKind kind) {
        return GlobalOpenTelemetry.getTracer("dev.bromo.aliyun-ons").spanBuilder(topic + " " + operation)
                .setSpanKind(kind)
                .setAttribute("messaging.system", "rocketmq")
                .setAttribute("messaging.destination.name", topic)
                .setAttribute("messaging.operation", operation);
    }

    private OnsTrace(SpanBuilder builder, Context parent, boolean producer, SendCallback callback) {
        this.producer = producer;
        this.callback = callback;
        span = builder.setParent(parent).startSpan();
        context = parent.with(span).with(CURRENT, this);
        scope = context.makeCurrent();
    }

    public static OnsTrace publish(Message message, String type, SendCallback callback) {
        if (message == null) return null;
        String kind = type.endsWith("TransactionProducerImpl") ? "transaction"
                : type.endsWith("OrderProducerImpl") ? "fifo"
                : message.getStartDeliverTime() > 0 ? "delay" : "normal";
        SpanBuilder builder = builder(message.getTopic(), "publish", SpanKind.PRODUCER)
                .setAttribute("messaging.rocketmq.message.type", kind);
        if (message.getTag() != null) builder.setAttribute("messaging.rocketmq.message.tag", message.getTag());
        if (message.getBody() != null) builder.setAttribute("messaging.message.body.size", message.getBody().length);
        if ("delay".equals(kind)) builder.setAttribute("messaging.rocketmq.message.delivery_timestamp",
                message.getStartDeliverTime());
        return new OnsTrace(builder, Context.current(), true, callback);
    }

    // Mutate only the SDK's wire copy. A caller can reuse the original message for another trace.
    public static void inject(com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.Message wire) {
        OnsTrace trace = Context.current().get(CURRENT);
        if (trace != null && trace.producer) {
            trace.converted = true;
            PROPAGATOR.inject(trace.context, wire,
                    com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.Message::putUserProperty);
        }
    }

    public static void broker(String address) {
        OnsTrace trace = Context.current().get(CURRENT);
        if (trace == null || !trace.producer || address == null) return;
        int split = address.lastIndexOf(':');
        if (split <= 0) return;
        String host = address.substring(0, split);
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        trace.address(host, Integer.parseInt(address.substring(split + 1)));
    }

    private void address(String host, int port) {
        if (!host.isEmpty() && port > 0 && port <= 65535) {
            span.setAttribute("server.address", host);
            span.setAttribute("server.port", (long) port);
        }
    }

    public static void group(String group) {
        OnsTrace trace = Context.current().get(CURRENT);
        if (trace != null && !trace.producer && group != null) {
            trace.span.setAttribute("messaging.rocketmq.client_group", group);
        }
    }

    public static OnsTrace process(List<MessageExt> messages, boolean batch, boolean check) {
        if (messages == null || messages.isEmpty()) return null;
        MessageExt first = messages.get(0);
        SpanBuilder builder = builder(first.getTopic(), check ? "check" : "process", SpanKind.CONSUMER);
        Context parent = Context.root();
        if (batch && messages.size() > 1) {
            builder.setAttribute("messaging.batch.message_count", messages.size());
            for (MessageExt message : messages) {
                link(builder, message.getProperties());
            }
        } else {
            parent = PROPAGATOR.extract(parent, first.getProperties(), GETTER);
            if (first.getMsgId() != null) builder.setAttribute("messaging.message.id", first.getMsgId());
            if (first.getTags() != null) builder.setAttribute("messaging.rocketmq.message.tag", first.getTags());
            if (first.getBody() != null) builder.setAttribute("messaging.message.body.size", first.getBody().length);
            builder.setAttribute("messaging.rocketmq.message.delivery_attempt", first.getReconsumeTimes() + 1L);
        }
        if (first.getStoreHost() instanceof InetSocketAddress) {
            InetSocketAddress endpoint = (InetSocketAddress) first.getStoreHost();
            builder.setAttribute("server.address", endpoint.getHostString()).setAttribute("server.port", endpoint.getPort());
        }
        return new OnsTrace(builder, parent, false, null);
    }

    public void consumed(Object status, Throwable error) {
        scope.close();
        String result = String.valueOf(status);
        if ("RECONSUME_LATER".equals(result) || "SUSPEND_CURRENT_QUEUE_A_MOMENT".equals(result)) {
            span.setStatus(StatusCode.ERROR, result);
        }
        if ("COMMIT_MESSAGE".equals(result) || "ROLLBACK_MESSAGE".equals(result) || "UNKNOW".equals(result)) {
            span.setAttribute("messaging.rocketmq.transaction.status", result);
        }
        finish(null, error);
    }

    public void sent(Message message, SendResult result, Throwable error) {
        scope.close();
        // An interceptor can veto sendAsync before conversion. No callback will follow.
        if (callback == null || error != null || !converted) {
            finish(result != null ? result.getMessageId() : error == null ? message.getMsgID() : null, error);
        }
    }

    private void finish(String id, Throwable error) {
        try {
            if (id != null) span.setAttribute("messaging.message.id", id);
            if (error != null) {
                span.setStatus(StatusCode.ERROR);
                span.setAttribute("error.type", error.getClass().getName());
            }
        } finally {
            span.end();
        }
    }

    @Override
    public void onSuccess(SendResult result) {
        try (Scope ignored = context.makeCurrent()) {
            callback.onSuccess(result);
        } finally {
            finish(result == null ? null : result.getMessageId(), null);
        }
    }

    @Override
    public void onException(OnExceptionContext failure) {
        try (Scope ignored = context.makeCurrent()) {
            callback.onException(failure);
        } finally {
            span.setStatus(StatusCode.ERROR);
            finish(failure == null ? null : failure.getMessageId(), failure == null ? null : failure.getException());
        }
    }

    // Poll only covers retrieval. The application may process the returned messages on any thread.
    public static void receive(long start, List<Message> messages, Throwable error) {
        if (error == null && (messages == null || messages.isEmpty())) return;
        SpanBuilder builder = GlobalOpenTelemetry.getTracer("dev.bromo.aliyun-ons").spanBuilder("receive")
                .setStartTimestamp(start, TimeUnit.MILLISECONDS).setSpanKind(SpanKind.CONSUMER)
                .setAttribute("messaging.system", "rocketmq").setAttribute("messaging.operation", "receive");
        if (error == null) {
            builder.setAttribute("messaging.batch.message_count", messages.size());
            String topic = messages.get(0).getTopic();
            for (Message message : messages) {
                if (topic != null && !topic.equals(message.getTopic())) topic = null;
                link(builder, message.getUserProperties());
            }
            if (topic != null) builder.setAttribute("messaging.destination.name", topic);
        }
        Span span = builder.startSpan();
        if (error != null) span.setStatus(StatusCode.ERROR).setAttribute("error.type", error.getClass().getName());
        span.end();
    }

    private static void link(SpanBuilder builder, Map<?, ?> properties) {
        if (properties == null) return;
        Context extracted = PROPAGATOR.extract(Context.root(), properties, GETTER);
        if (Span.fromContext(extracted).getSpanContext().isValid()) {
            builder.addLink(Span.fromContext(extracted).getSpanContext());
        }
    }

    static final class PropertiesGetter implements TextMapGetter<Map<?, ?>> {
        @Override public Iterable<String> keys(Map<?, ?> properties) {
            List<String> keys = new ArrayList<>();
            for (Object key : properties.keySet()) {
                if (key instanceof String) keys.add((String) key);
            }
            return keys;
        }

        @Override public String get(Map<?, ?> properties, String key) {
            Object value = properties == null ? null : properties.get(key);
            return value instanceof String ? (String) value : null;
        }
    }
}
