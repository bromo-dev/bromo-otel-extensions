/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import apache.rocketmq.v2.Address;
import apache.rocketmq.v2.AddressScheme;
import apache.rocketmq.v2.Broker;
import apache.rocketmq.v2.Endpoints;
import apache.rocketmq.v2.MessageQueue;
import apache.rocketmq.v2.Permission;
import apache.rocketmq.v2.Resource;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.context.Context;
import java.util.List;
import java.util.Map;
import org.apache.rocketmq.client.apis.message.MessageId;
import org.apache.rocketmq.client.java.impl.producer.SendReceiptImpl;
import org.apache.rocketmq.client.java.message.MessageIdCodec;
import org.apache.rocketmq.client.java.message.MessageViewImpl;
import org.apache.rocketmq.client.java.route.MessageQueueImpl;
import org.junit.jupiter.api.Test;

class RocketMqBrokerTest {
    private final RocketMqBroker broker = new RocketMqBroker();

    private MessageQueueImpl route(String... hosts) {
        var endpoints = Endpoints.newBuilder().setScheme(AddressScheme.IPv4);
        for (String host : hosts) endpoints.addAddresses(Address.newBuilder().setHost(host).setPort(8080));
        return new MessageQueueImpl(MessageQueue.newBuilder().setTopic(Resource.newBuilder().setName("topic"))
                .setPermission(Permission.WRITE).setBroker(Broker.newBuilder().setName("broker")
                        .setEndpoints(endpoints)).build());
    }

    private MessageViewImpl message(MessageQueueImpl queue) {
        return new MessageViewImpl(MessageIdCodec.getInstance().nextMessageId(), "topic", new byte[0], "tag",
                null, null, List.of(), Map.of(), "localhost", 1L, 1, queue, "handle", 0L, false, null);
    }

    @Test
    void usesTheSelectedRouteForPublishReceiveAndProcess() throws Exception {
        var queue = route("127.0.0.1");
        var view = message(queue);
        var constructor = SendReceiptImpl.class.getDeclaredConstructor(
                MessageId.class, String.class, MessageQueueImpl.class, long.class);
        constructor.setAccessible(true);
        var receipt = constructor.newInstance(view.getMessageId(), "", queue, 0L);
        var publish = Attributes.builder();
        var receive = Attributes.builder();
        var process = Attributes.builder();
        broker.onEnd(publish, Context.root(), new Object(), receipt, null);
        broker.onEnd(receive, Context.root(), new Object(), List.of(view), null);
        broker.onStart(process, Context.root(), view);
        for (var attributes : List.of(publish.build(), receive.build(), process.build())) {
            assertThat(attributes.get(AttributeKey.stringKey("server.address"))).isEqualTo("127.0.0.1");
            assertThat(attributes.get(AttributeKey.longKey("server.port"))).isEqualTo(8080L);
        }
    }

    @Test
    void skipsFailedSendsEmptyReceivesAndAmbiguousRoutes() {
        var attrs = Attributes.builder();
        broker.onEnd(attrs, Context.root(), new Object(), null, new IllegalStateException());
        broker.onEnd(attrs, Context.root(), new Object(), List.of(), null);
        broker.onStart(attrs, Context.root(), message(route("127.0.0.1", "127.0.0.2")));
        assertThat(attrs.build().isEmpty()).isTrue();
    }
}
