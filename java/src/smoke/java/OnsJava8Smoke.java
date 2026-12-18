/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package com.aliyun.openservices.ons.api.impl.rocketmq;

import com.aliyun.openservices.ons.api.Action;
import com.aliyun.openservices.ons.api.Message;
import com.aliyun.openservices.ons.api.ONSFactory;
import com.aliyun.openservices.ons.api.Producer;
import com.aliyun.openservices.ons.api.PropertyKeyConst;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.client.producer.DefaultMQProducer;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.common.ServiceState;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.MessageExt;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.Properties;

/** Verify the injected helpers on Java 8 with only the ONS SDK and its dependencies on the application class path. */
public final class OnsJava8Smoke {
    private static final String TOPIC = "smoke";
    private static final String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-";
    private static final String PARENT = TRACE + "00f067aa0ba902b7-01";

    public static void main(String[] args) throws Exception {
        Properties properties = new Properties();
        properties.setProperty(PropertyKeyConst.AccessKey, "fixture");
        properties.setProperty(PropertyKeyConst.SecretKey, "fixture");
        properties.setProperty(PropertyKeyConst.NAMESRV_ADDR, "127.0.0.1:9876");
        properties.setProperty(PropertyKeyConst.GROUP_ID, "GID_smoke");

        // Replace the network boundary before invoking the real SDK. Neither client is started.
        Producer producer = ONSFactory.createProducer(properties);
        LocalTransport transport = new LocalTransport();
        replace(transport.getDefaultMQProducerImpl(), "serviceState", ServiceState.RUNNING);
        replace(producer, "defaultMQProducer", transport);
        ConsumerImpl consumer = new ConsumerImpl(properties);
        consumer.subscribe(TOPIC, "*", (message, context) -> {
            producer.sendOneway(new Message(TOPIC, "test", new byte[] {1}));
            return Action.CommitMessage;
        });

        MessageExt incoming = new MessageExt();
        incoming.setTopic(TOPIC);
        incoming.putUserProperty("traceparent", PARENT);
        incoming.putUserProperty("x-request-id", "req-java8");
        ConsumeConcurrentlyStatus status = consumer.new MessageListenerImpl()
                .consumeMessage(Collections.singletonList(incoming), null);
        if (status != ConsumeConcurrentlyStatus.CONSUME_SUCCESS || transport.parent == null
                || !transport.parent.startsWith(TRACE) || PARENT.equals(transport.parent)
                || !"req-java8".equals(transport.requestId)) {
            throw new AssertionError("ONS did not propagate the incoming context");
        }

        producer.sendOneway(new Message(TOPIC, "test", new byte[] {2}));
        if (transport.parent == null || transport.parent.startsWith(TRACE) || transport.requestId != null) {
            throw new AssertionError("Unexpected context on an independent send");
        }
        System.out.println("ons-java8-smoke: passed on Java " + System.getProperty("java.version"));
    }

    private static void replace(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static final class LocalTransport extends DefaultMQProducer {
        private String parent;
        private String requestId;

        @Override
        public void sendOneway(com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.Message message) {
            parent = message.getProperty("traceparent");
            requestId = message.getProperty("x-request-id");
        }
    }
}
