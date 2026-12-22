/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.http;

import static io.opentelemetry.api.common.AttributeKey.stringKey;
import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.Test;

class HttpClientPathsTest {
    @Test void groupsIdsWithoutCopyingQueriesFragmentsOrCredentials() {
        for (String id : new String[] {"123", "f47ac10b-58cc-4372-a567-0e02b2c3d479", "user%40example.org",
                "abc123", "a;b", "a.b", "a%2Fb", "0123456789abcdef"}) {
            assertThat(HttpClientPaths.path("https://user:pass@example.org:8443/v1/items/" + id + "?a=b#c"))
                    .isEqualTo("/v1/items/{id}");
        }
        assertThat(HttpClientPaths.path("https://example.org/v2/item-list/getInfo")).isEqualTo("/v2/item-list/getInfo");
        assertThat(HttpClientPaths.path("https://example.org?x=/a")).isEqualTo("/");
        assertThat(HttpClientPaths.path("https://example.org/a#x/y")).isEqualTo("/a");
        assertThat(HttpClientPaths.path("https://example.org/a?x=/y")).isEqualTo("/a");
        assertThat(HttpClientPaths.path("https://example.org/reset-token/secret")).isEqualTo("/reset-token/{id}");
        assertThat(HttpClientPaths.path("not a URL")).isNull();
        assertThat(HttpClientPaths.path("file:///tmp/file")).isNull();
        assertThat(HttpClientPaths.path(null)).isNull();
    }

    @Test void onlyEnrichesHttpClientsAndHonorsExistingNamesAndAttributes() {
        try (var sdk = SdkTracerProvider.builder().addSpanProcessor(new HttpClientPaths(10)).build()) {
            var tracer = sdk.get("test");
            var builder = tracer.spanBuilder("GET").setSpanKind(SpanKind.CLIENT)
                    .setAttribute("http.request.method", "GET").setAttribute("url.full", "https://example.org/items/123");
            var client = (ReadWriteSpan) builder.startSpan();
            assertThat(client.getName()).isEqualTo("GET /items/{id}");
            assertThat(client.getAttribute(stringKey("url.template"))).isEqualTo("/items/{id}");
            assertThat(client.getAttribute(stringKey("endpoint"))).isEqualTo("/items/{id}");
            assertThat(client.getAttribute(stringKey("url.full"))).isEqualTo("https://example.org/items/123");
            assertThat(client.getAttribute(stringKey("http.route"))).isNull();
            client.end();

            var custom = (ReadWriteSpan) tracer.spanBuilder("custom").setSpanKind(SpanKind.CLIENT)
                    .setAttribute("http.request.method", "GET").setAttribute("url.template", "/items/{itemId}")
                    .setAttribute("url.full", "https://example.org/items/123").startSpan();
            assertThat(custom.getName()).isEqualTo("custom");
            assertThat(custom.getAttribute(stringKey("endpoint"))).isEqualTo("/items/{itemId}");
            custom.end();

            var server = (ReadWriteSpan) tracer.spanBuilder("GET").setSpanKind(SpanKind.SERVER)
                    .setAttribute("http.request.method", "GET").setAttribute("url.full", "https://example.org/items/123")
                    .startSpan();
            assertThat(server.getAttribute(stringKey("endpoint"))).isNull();
            server.end();
            var other = (ReadWriteSpan) tracer.spanBuilder("db").setSpanKind(SpanKind.CLIENT).startSpan();
            assertThat(other.getAttribute(stringKey("endpoint"))).isNull();
            other.end();
        }
    }

    @Test void capsNewTemplatesButKeepsKnownRoutes() {
        try (var sdk = SdkTracerProvider.builder().addSpanProcessor(new HttpClientPaths(1)).build()) {
            for (String path : new String[] {"/items/1", "/other", "/items/2"}) {
                var span = (ReadWriteSpan) sdk.get("test").spanBuilder("GET").setSpanKind(SpanKind.CLIENT)
                        .setAttribute("http.request.method", "GET")
                        .setAttribute("url.full", "https://example.org" + path).startSpan();
                assertThat(span.getName()).isEqualTo(path.equals("/other") ? "GET" : "GET /items/{id}");
                span.end();
            }
        }
    }
}
