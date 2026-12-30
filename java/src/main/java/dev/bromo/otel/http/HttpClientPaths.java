/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.http;

import dev.bromo.otel.Constants.Config;
import dev.bromo.otel.Constants.Telemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;

/** Groups HTTP client spans by path unless the deployment explicitly opts out. */
public final class HttpClientPaths implements AutoConfigurationCustomizerProvider, SpanProcessor {
    private static final AttributeKey<String> METHOD = AttributeKey.stringKey(Telemetry.HTTP_METHOD);
    private static final AttributeKey<String> URL = AttributeKey.stringKey(Telemetry.URL_FULL);
    private static final AttributeKey<String> TEMPLATE = AttributeKey.stringKey(Telemetry.URL_TEMPLATE);
    private static final AttributeKey<String> ENDPOINT = AttributeKey.stringKey(Telemetry.ENDPOINT);
    private final ClientRoutes routes;

    public HttpClientPaths() {
        routes = new ClientRoutes();
    }

    HttpClientPaths(int limit) {
        routes = new ClientRoutes(limit);
    }

    @Override public void customize(AutoConfigurationCustomizer customizer) {
        customizer.addTracerProviderCustomizer((builder, config) ->
                config.getBoolean(Config.HTTP_CLIENT_PATHS_ENABLED, Config.HTTP_CLIENT_PATHS_DEFAULT)
                        ? builder.addSpanProcessor(this) : builder);
    }

    @Override public void onStart(Context parent, ReadWriteSpan span) {
        if (span.getKind() != SpanKind.CLIENT) return;
        String method = span.getAttribute(METHOD);
        if (method == null) return;
        String template = span.getAttribute(TEMPLATE);
        String route = routes.resolve(template, span.getAttribute(URL));
        if (route == null) return;
        if (ClientRoutes.missing(template)) span.setAttribute(TEMPLATE, route);
        if (ClientRoutes.missing(span.getAttribute(ENDPOINT))) span.setAttribute(ENDPOINT, route);
        if (method.equals(span.getName())) span.updateName(method + " " + route);
    }

    @Override public boolean isStartRequired() { return true; }
    @Override public boolean isEndRequired() { return false; }
    @Override public void onEnd(ReadableSpan span) {}
}
