/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aliyun.openservices.ons.api.Action;
import com.aliyun.openservices.ons.api.OnExceptionContext;
import com.aliyun.openservices.ons.api.PropertyKeyConst;
import com.aliyun.openservices.ons.api.impl.ONSFactoryImpl;
import com.aliyun.openservices.ons.api.impl.rocketmq.BatchConsumerImpl;
import com.aliyun.openservices.ons.api.impl.rocketmq.ConsumerImpl;
import com.aliyun.openservices.ons.api.impl.rocketmq.OrderConsumerImpl;
import com.aliyun.openservices.ons.api.impl.rocketmq.ProducerImpl;
import com.aliyun.openservices.ons.api.impl.rocketmq.PullConsumerImpl;
import com.aliyun.openservices.ons.api.impl.rocketmq.TransactionProducerImpl;
import com.aliyun.openservices.ons.api.transaction.TransactionStatus;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.consumer.DefaultLitePullConsumer;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.consumer.listener.ConsumeConcurrentlyContext;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.consumer.listener.MessageListenerOrderly;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.impl.producer.DefaultMQProducerImpl;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.producer.DefaultMQProducer;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.producer.SendCallback;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.producer.SendResult;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.producer.TransactionMQProducer;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.Message;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.MessageAccessor;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.MessageExt;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.MessageQueue;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** Use the SDK's actual conversion and listener adapters, without starting its network services. */
class OnsIT {
    private static final String TOPIC = "test-topic";

    static Properties settings() {
        Properties p = new Properties();
        p.setProperty(PropertyKeyConst.NAMESRV_ADDR, "127.0.0.1:9876");
        p.setProperty(PropertyKeyConst.AccessKey, "fixture");
        p.setProperty(PropertyKeyConst.SecretKey, "fixture");
        p.setProperty(PropertyKeyConst.GROUP_ID, "GID_test");
        p.setProperty(PropertyKeyConst.MsgTraceSwitch, "false");
        return p;
    }

    static Object adapter(Object consumer, String name) throws Exception {
        var type = consumer.getClass();
        var constructor = Class.forName(type.getName() + "$" + name).getDeclaredConstructor(type);
        constructor.setAccessible(true);
        return constructor.newInstance(consumer);
    }

    @Test
    void keepsContextAcrossSdkConversionAndCleansUpOnRetryAndException() throws Exception {
        var producer = new ProducerImpl(settings()) {
            @Override protected void checkONSProducerServiceState(DefaultMQProducerImpl ignored) {}
        };
        var delivered = new MessageExt();
        delivered.setBornHost(new InetSocketAddress("127.0.0.1", 3000));
        delivered.setStoreHost(new InetSocketAddress("127.0.0.1", 10911));
        var field = ProducerImpl.class.getDeclaredField("defaultMQProducer");
        field.setAccessible(true);
        field.set(producer, new DefaultMQProducer() {
            @Override public SendResult send(Message m) {
                delivered.setBody(m.getBody());
                delivered.setTopic(m.getTopic());
                delivered.setMsgId("example-id");
                MessageAccessor.setProperties(delivered, m.getProperties());
                var result = new SendResult();
                result.setMsgId(delivered.getMsgId());
                result.setMessageQueue(new MessageQueue(TOPIC, "broker", 0));
                return result;
            }
        });
        var parent = GlobalOpenTelemetry.getTracer("test").spanBuilder("caller").startSpan();
        var request = Baggage.builder().put("request_id", "example-id").build();
        try (Scope ignored = parent.makeCurrent(); Scope id = request.makeCurrent()) {
            var message = new com.aliyun.openservices.ons.api.Message(TOPIC, "tag", new byte[]{1});
            message.putUserProperties("example", "unchanged");
            assertThat(producer.send(message).getMessageId()).isEqualTo("example-id");
            assertThat(message.getUserProperties("traceparent")).isNull();
            assertThat(Span.current().getSpanContext()).isEqualTo(parent.getSpanContext());
        } finally {
            parent.end();
        }
        String traceId = parent.getSpanContext().getTraceId();
        assertThat(delivered.getProperty("traceparent")).contains(traceId)
                .doesNotContain(parent.getSpanContext().getSpanId());
        assertThat(delivered.getProperty("x-request-id")).isEqualTo("example-id");
        assertThat(delivered.getProperty("example")).isEqualTo("unchanged");
        var consumer = new ConsumerImpl(settings());
        consumer.subscribe(TOPIC, "*", (msg, ctx) -> {
            assertThat(Span.current().getSpanContext().getTraceId()).isEqualTo(traceId);
            assertThat(Baggage.current().getEntryValue("request_id")).isEqualTo("example-id");
            return Action.ReconsumeLater;
        });
        var listener = (MessageListenerConcurrently) adapter(consumer, "MessageListenerImpl");
        assertThat(listener.consumeMessage(List.of(delivered), null).name()).isEqualTo("RECONSUME_LATER");
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
        var ordered = new OrderConsumerImpl(settings());
        ordered.subscribe(TOPIC, "*", (msg, ctx) -> {
            assertThat(Span.current().getSpanContext().getTraceId()).isEqualTo(traceId);
            throw new IllegalStateException("business error");
        });
        var order = (MessageListenerOrderly) adapter(ordered, "MessageListenerOrderlyImpl");
        assertThatThrownBy(() -> order.consumeMessage(List.of(delivered), null))
                .isInstanceOf(IllegalStateException.class).hasMessage("business error");
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
        assertThat(Baggage.current().getEntryValue("request_id")).isNull();
    }
    @Test
    void completesAsyncOnCallbackAndPropagatesOneWay() throws Exception {
        var producer = new ProducerImpl(settings()) {
            @Override protected void checkONSProducerServiceState(DefaultMQProducerImpl ignored) {}
        };
        var wire = new AtomicReference<Message>();
        var completion = new AtomicReference<SendCallback>();
        var field = ProducerImpl.class.getDeclaredField("defaultMQProducer");
        field.setAccessible(true);
        field.set(producer, new DefaultMQProducer() {
            @Override public void sendOneway(Message m) { wire.set(m); }
            @Override public void send(Message m, SendCallback callback) {
                wire.set(m);
                completion.set(callback);
            }
        });
        var message = new com.aliyun.openservices.ons.api.Message(TOPIC, "tag", new byte[]{1});
        producer.sendOneway(message);
        String first = wire.get().getProperty("traceparent");
        assertThat(first).isNotBlank();
        var seen = new AtomicReference<String>();
        var callback = new com.aliyun.openservices.ons.api.SendCallback() {
            @Override public void onSuccess(com.aliyun.openservices.ons.api.SendResult result) {
                seen.set(Span.current().getSpanContext().getSpanId());
            }
            @Override public void onException(OnExceptionContext error) {
                seen.set(Span.current().getSpanContext().getSpanId());
            }
        };
        producer.sendAsync(message, callback);
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
        var result = new SendResult();
        result.setMessageQueue(new MessageQueue(TOPIC, "broker", 0));
        result.setMsgId("async-id");
        completion.get().onSuccess(result);
        assertThat(wire.get().getProperty("traceparent")).isNotEqualTo(first).contains(seen.get());
        producer.sendAsync(message, callback);
        completion.get().onException(new IllegalStateException("send failed"));
        assertThat(wire.get().getProperty("traceparent")).contains(seen.get());
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
    }

    private static MessageExt incoming(String trace) {
        var m = new MessageExt();
        m.setTopic(TOPIC);
        m.setBody(new byte[]{1});
        m.setBornHost(new InetSocketAddress("127.0.0.1", 3000));
        m.setStoreHost(new InetSocketAddress("127.0.0.1", 10911));
        m.setMsgId("example");
        m.putUserProperty("traceparent", "00-" + trace + "-abcdef1234567890-01");
        return m;
    }

    @Test
    void transactionCheckRestoresTheProducerContext() throws Exception {
        String trace = "1234567890abcdef1234567890abcdef";
        var producer = new ONSFactoryImpl().createTransactionProducer(settings(), message -> {
            assertThat(Span.current().getSpanContext().getTraceId()).isEqualTo(trace);
            return TransactionStatus.CommitTransaction;
        });
        var field = TransactionProducerImpl.class.getDeclaredField("transactionMQProducer");
        field.setAccessible(true);
        var client = (TransactionMQProducer) field.get(producer);
        var status = client.getTransactionCheckListener().checkLocalTransactionState(incoming(trace));
        assertThat(status.name()).isEqualTo("COMMIT_MESSAGE");
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
    }

    @Test
    void batchesDoNotInheritAnySingleMessagesIdentity() throws Exception {
        var messages = List.of(incoming("a".repeat(32)), incoming("b".repeat(32)));
        var batch = new BatchConsumerImpl(settings());
        batch.subscribe(TOPIC, "*", (list, context) -> {
            assertThat(list).hasSize(2);
            var current = Span.current().getSpanContext();
            assertThat(current.isValid()).isTrue();
            assertThat(current.getTraceId()).isNotIn("a".repeat(32), "b".repeat(32));
            return Action.CommitMessage;
        });
        var table = BatchConsumerImpl.class.getDeclaredField("subscribeTable");
        table.setAccessible(true);
        var ctor = Class.forName(BatchConsumerImpl.class.getName() + "$BatchMessageListenerImpl")
                .getDeclaredConstructor(BatchConsumerImpl.class, ConcurrentMap.class);
        ctor.setAccessible(true);
        var listener = (MessageListenerConcurrently) ctor.newInstance(batch, table.get(batch));
        var ctx = new ConsumeConcurrentlyContext() {
            @Override public MessageQueue getMessageQueue() { return new MessageQueue(TOPIC, "broker", 0); }
        };
        assertThat(listener.consumeMessage(messages, ctx).name()).isEqualTo("CONSUME_SUCCESS");
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
    }

    @Test
    void pollPreservesMessagesAndDoesNotLeakAContextIntoTheCaller() throws Exception {
        var consumer = new PullConsumerImpl(settings());
        var client = PullConsumerImpl.class.getDeclaredField("litePullConsumer");
        client.setAccessible(true);
        client.set(consumer, new DefaultLitePullConsumer() {
            @Override public List<MessageExt> poll(long timeout) {
                return List.of(incoming("a".repeat(32)), incoming("b".repeat(32)));
            }
        });
        var messages = consumer.poll(10);
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).getUserProperties("traceparent")).contains("a".repeat(32));
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
    }
}
