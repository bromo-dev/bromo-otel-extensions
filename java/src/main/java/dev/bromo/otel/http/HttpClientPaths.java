/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.http;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Groups HTTP client spans by path unless the deployment explicitly opts out. */
public final class HttpClientPaths implements AutoConfigurationCustomizerProvider, SpanProcessor {
    private static final AttributeKey<String> METHOD = AttributeKey.stringKey("http.request.method");
    private static final AttributeKey<String> URL = AttributeKey.stringKey("url.full");
    private static final AttributeKey<String> TEMPLATE = AttributeKey.stringKey("url.template");
    private static final AttributeKey<String> ENDPOINT = AttributeKey.stringKey("endpoint");
    private static final Pattern LITERAL = Pattern.compile("[a-zA-Z][a-zA-Z_-]{0,31}|v[0-9]{1,2}");
    private static final Pattern HEX_ID = Pattern.compile("[a-fA-F]{12,}");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{[a-zA-Z_][a-zA-Z_0-9]{0,31}\\}");
    private static final Pattern SENSITIVE = Pattern.compile("(?i).*(token|password|secret|key|email|phone|username)s?");
    private final Set<String> routes = ConcurrentHashMap.newKeySet();
    private final int limit;

    public HttpClientPaths() {
        this(512);
    }

    HttpClientPaths(int limit) {
        this.limit = limit;
    }

    @Override public void customize(AutoConfigurationCustomizer customizer) {
        customizer.addTracerProviderCustomizer((builder, config) ->
                config.getBoolean("bromo.otel.http.client.paths.enabled", true)
                        ? builder.addSpanProcessor(this) : builder);
    }

    @Override public void onStart(Context parent, ReadWriteSpan span) {
        if (span.getKind() != SpanKind.CLIENT) return;
        String method = span.getAttribute(METHOD);
        if (method == null) return;
        String template = span.getAttribute(TEMPLATE);
        String route = template == null ? path(span.getAttribute(URL)) : normalize(template, true);
        if (route == null || !admit(route)) return;
        if (template == null) span.setAttribute(TEMPLATE, route);
        if (span.getAttribute(ENDPOINT) == null) span.setAttribute(ENDPOINT, route);
        if (method.equals(span.getName())) span.updateName(method + " " + route);
    }

    // Never retain full URLs. Keep previously admitted paths stable when the budget is exhausted.
    private boolean admit(String route) {
        if (routes.contains(route)) return true;
        synchronized (routes) {
            if (routes.size() >= limit) return routes.contains(route);
            routes.add(route);
            return true;
        }
    }

    static String path(String url) {
        return normalize(url, false);
    }

    private static String normalize(String url, boolean template) {
        if (url == null || url.isEmpty() || url.startsWith("//")) return null;
        int start = 0;
        if (!template || !url.startsWith("/")) {
            int authority = url.regionMatches(true, 0, "https://", 0, 8) ? 8
                    : url.regionMatches(true, 0, "http://", 0, 7) ? 7 : -1;
            if (authority < 0) return null;
            start = authority;
            while (start < url.length() && "/?#".indexOf(url.charAt(start)) < 0) start++;
            if (start == authority) return null;
        }
        int end = start;
        while (end < url.length() && "?#".indexOf(url.charAt(end)) < 0) {
            if (end - start >= 512) return null;
            end++;
        }
        StringBuilder result = new StringBuilder();
        boolean redact = false;
        for (String part : url.substring(start, end).split("/")) {
            if (part.isEmpty()) continue;
            boolean variable = template && PLACEHOLDER.matcher(part).matches();
            boolean literal = !redact && LITERAL.matcher(part).matches() && !HEX_ID.matcher(part).matches();
            result.append('/').append(variable || literal ? part : "{id}");
            redact = literal && SENSITIVE.matcher(part).matches();
        }
        return result.length() == 0 ? "/" : result.toString();
    }

    @Override public boolean isStartRequired() { return true; }
    @Override public boolean isEndRequired() { return false; }
    @Override public void onEnd(ReadableSpan span) {}
}
