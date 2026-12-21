/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import io.opentelemetry.javaagent.extension.ignore.IgnoredTypesBuilder;
import io.opentelemetry.javaagent.extension.ignore.IgnoredTypesConfigurer;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;

public final class EndpointAllowlist implements IgnoredTypesConfigurer {
    @Override public void configure(IgnoredTypesBuilder builder, ConfigProperties config) {
        if (config.getBoolean("bromo.prometheus.enabled", false)) {
            builder.allowClass(PrometheusModule.LEGACY);
            builder.allowClass(PrometheusModule.BOOT4);
        }
    }
}
