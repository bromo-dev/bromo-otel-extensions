/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.messaging;

import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.context.Context;
import io.opentelemetry.instrumentation.api.incubator.instrumenter.InstrumenterCustomizer;
import io.opentelemetry.instrumentation.api.incubator.instrumenter.InstrumenterCustomizerProvider;
import io.opentelemetry.instrumentation.api.instrumenter.AttributesExtractor;
import java.util.List;

/** Enrich the agent's own spans. Only the SDK knows the destination selected by routing. */
public final class RocketMqBroker implements InstrumenterCustomizerProvider, AttributesExtractor<Object, Object> {
    @Override
    public void customize(InstrumenterCustomizer customizer) {
        if ("io.opentelemetry.rocketmq-client-5.0".equals(customizer.getInstrumentationName())) {
            customizer.addAttributesExtractor(this);
        }
    }

    @Override
    public void onStart(AttributesBuilder attributes, Context parent, Object request) {
        if (request != null && request.getClass().getName().equals(
                "org.apache.rocketmq.client.java.message.MessageViewImpl")) {
            extract(attributes, request);
        }
    }

    @Override
    public void onEnd(AttributesBuilder attributes, Context context, Object request, Object response, Throwable error) {
        if (response instanceof List) {
            List<?> messages = (List<?>) response;
            if (!messages.isEmpty()) extract(attributes, messages.get(0)); // One receive per queue.
        } else if (response != null && response.getClass().getName().equals(
                "org.apache.rocketmq.client.java.impl.producer.SendReceiptImpl")) {
            extract(attributes, response);
        }
    }

    // The SDK lives in the application's class loader, not in the SPI provider's loader.
    private static void extract(AttributesBuilder attributes, Object source) {
        if (source == null) return;
        try {
            Object endpoints = source.getClass().getMethod("getEndpoints").invoke(source);
            if (endpoints == null) return;
            List<?> addresses = (List<?>) endpoints.getClass().getMethod("getAddresses").invoke(endpoints);
            if (addresses == null || addresses.size() != 1) return;
            Object address = addresses.get(0);
            String host = (String) address.getClass().getMethod("getHost").invoke(address);
            int port = (int) address.getClass().getMethod("getPort").invoke(address);
            if (host != null && !host.isEmpty() && port > 0 && port <= 65535) {
                attributes.put("server.address", host).put("server.port", (long) port);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Custom implementations or new SDKs can omit the route. Leave the original span intact.
        }
    }
}
