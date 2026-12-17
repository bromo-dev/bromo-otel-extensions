/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.servicename;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.opentelemetry.sdk.resources.Resource;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Prefixes the service name detected by the agent when the deployment opts in. */
public final class ServiceNamePrefixCustomizerProvider implements AutoConfigurationCustomizerProvider {

    private static final Logger LOG = Logger.getLogger(ServiceNamePrefixCustomizerProvider.class.getName());
    private static final AttributeKey<String> SERVICE_NAME = AttributeKey.stringKey("service.name");

    @Override
    public void customize(AutoConfigurationCustomizer customizer) {
        customizer.addResourceCustomizer((resource, config) -> {
            Resource result = applyPrefix(resource, config);
            LOG.log(Level.INFO, "bromo-otel-java-extension - service.name: {0}", result.getAttribute(SERVICE_NAME));
            return result;
        });
    }

    static Resource applyPrefix(Resource resource, ConfigProperties config) {
        String prefix = config.getString("otel.service.name.prefix", "").trim();
        if (prefix.isEmpty()
                || !config.getString("otel.service.name", "").trim().isEmpty()
                || config.getMap("otel.resource.attributes").containsKey(SERVICE_NAME.getKey())) {
            return resource;
        }

        String name = resource.getAttribute(SERVICE_NAME);
        String qualifiedPrefix = prefix + "-";
        if (name == null
                || name.trim().isEmpty()
                || name.equals("unknown_service")
                || name.startsWith("unknown_service:")
                || name.startsWith(qualifiedPrefix)) {
            return resource;
        }

        return resource.toBuilder().put(SERVICE_NAME, qualifiedPrefix + name).build();
    }
}
