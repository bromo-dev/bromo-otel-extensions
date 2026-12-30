/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.servicename;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.sdk.autoconfigure.spi.internal.DefaultConfigProperties;
import io.opentelemetry.sdk.resources.Resource;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ServiceNamePrefixCustomizerProviderTest {
    private static final AttributeKey<String> SERVICE_NAME = AttributeKey.stringKey("service.name");
    private static final AttributeKey<String> EXTRA = AttributeKey.stringKey("test.attribute");
    private static final String PREFIX = "otel.service.name.prefix";

    @Test
    void prefixesDetectedNameAndPreservesOtherResourceData() {
        Resource original = Resource.create(Attributes.of(SERVICE_NAME, "orders", EXTRA, "value"), "https://example.com/schema");

        Resource prefixed = apply(original, Map.of(PREFIX, " example "));

        assertThat(prefixed.getAttribute(SERVICE_NAME)).isEqualTo("example-orders");
        assertThat(prefixed.getAttribute(EXTRA)).isEqualTo("value");
        assertThat(prefixed.getSchemaUrl()).isEqualTo(original.getSchemaUrl());
    }

    @Test
    void keepsExplicitNamesAndSkipsMissingOrAlreadyPrefixedNames() {
        Resource original = Resource.create(Attributes.of(SERVICE_NAME, "orders"));
        assertThat(apply(original, Map.of())).isSameAs(original);
        assertThat(apply(original, Map.of(PREFIX, "example", "otel.service.name", "orders"))).isSameAs(original);
        assertThat(apply(original, Map.of(PREFIX, "example", "otel.resource.attributes", "service.name=orders")))
                .isSameAs(original);

        for (String name : new String[] {"", "example-orders", "unknown_service", "unknown_service:java"}) {
            Resource excluded = Resource.create(Attributes.of(SERVICE_NAME, name));
            assertThat(apply(excluded, Map.of(PREFIX, "example"))).isSameAs(excluded);
        }
    }

    @Test
    void deploymentNameOverridesDetectionWithOrWithoutPrefix() {
        Resource original = Resource.create(Attributes.of(SERVICE_NAME, "orders"));
        assertThat(apply(original, Map.of("service.name", " payments "))
                .getAttribute(SERVICE_NAME)).isEqualTo("payments");
        assertThat(apply(original, Map.of(PREFIX, "example", "service.name", "payments"))
                .getAttribute(SERVICE_NAME)).isEqualTo("example-payments");
        assertThat(apply(original, Map.of(PREFIX, "example", "service.name", "example-payments"))
                .getAttribute(SERVICE_NAME)).isEqualTo("example-payments");
        assertThat(apply(original, Map.of(PREFIX, "example", "service.name", "  "))
                .getAttribute(SERVICE_NAME)).isEqualTo("example-orders");
        assertThat(apply(Resource.empty(), Map.of(PREFIX, "example", "service.name", "payments"))
                .getAttribute(SERVICE_NAME)).isEqualTo("example-payments");
    }

    @Test
    void explicitOtelNamesOverrideDeploymentNameAndPrefix() {
        Resource original = Resource.create(Attributes.of(SERVICE_NAME, "orders"));
        assertThat(apply(original, Map.of(PREFIX, "example", "otel.service.name", "orders",
                "service.name", "payments")))
                .isSameAs(original);
        assertThat(apply(original, Map.of(PREFIX, "example", "otel.resource.attributes", "service.name=orders",
                "service.name", "payments"))).isSameAs(original);
    }

    private static Resource apply(Resource resource, Map<String, String> config) {
        return ServiceNamePrefixCustomizerProvider.applyServiceName(
                resource, DefaultConfigProperties.createFromMap(config));
    }
}
