/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import dev.bromo.otel.Constants.Config;
import dev.bromo.otel.Constants.Instrumentation;
import io.opentelemetry.javaagent.extension.ignore.IgnoredTypesBuilder;
import io.opentelemetry.javaagent.extension.ignore.IgnoredTypesConfigurer;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;

public final class RegistryAllowlist implements IgnoredTypesConfigurer {
    @Override public void configure(IgnoredTypesBuilder builder, ConfigProperties config) {
        if (config.getBoolean(Config.PROMETHEUS_ENABLED, Config.PROMETHEUS_DEFAULT)) {
            builder.allowClass(Instrumentation.SINGLETONS);
        }
    }
}
