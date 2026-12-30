/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.servicename;

import dev.bromo.otel.Constants.Config;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.opentelemetry.sdk.resources.Resource;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Applies deployment service names and prefixes while preserving explicit OpenTelemetry names. */
public final class ServiceNamePrefixCustomizerProvider implements AutoConfigurationCustomizerProvider {

    private static final Logger LOG = Logger.getLogger(ServiceNamePrefixCustomizerProvider.class.getName());
    private static final AttributeKey<String> SERVICE_NAME = AttributeKey.stringKey(Config.SERVICE_NAME);

    @Override
    public void customize(AutoConfigurationCustomizer customizer) {
        customizer.addResourceCustomizer((resource, config) -> {
            Resource result = applyServiceName(resource, config);
            LOG.log(Level.INFO, "bromo-otel-java-extension - service.name: {0}", result.getAttribute(SERVICE_NAME));
            return result;
        });
    }

    static Resource applyServiceName(Resource resource, ConfigProperties config) {
        if (!config.getString(Config.OTEL_SERVICE_NAME, "").trim().isEmpty()
                || config.getMap(Config.RESOURCE_ATTRIBUTES).containsKey(SERVICE_NAME.getKey())) {
            return resource;
        }

        String detected = resource.getAttribute(SERVICE_NAME);
        String name = config.getString(Config.SERVICE_NAME, "").trim();
        if (name.isEmpty()) {
            name = detected;
        }
        if (name == null || name.trim().isEmpty()) {
            return resource;
        }

        String prefix = config.getString(Config.SERVICE_NAME_PREFIX, "").trim();
        if (!prefix.isEmpty()
                && !name.equals(Config.UNKNOWN_SERVICE)
                && !name.startsWith(Config.UNKNOWN_SERVICE_PREFIX)
                && !name.startsWith(prefix + Config.PREFIX_SEPARATOR)) {
            name = prefix + Config.PREFIX_SEPARATOR + name;
        }
        return name.equals(detected) ? resource : resource.toBuilder().put(SERVICE_NAME, name).build();
    }
}
