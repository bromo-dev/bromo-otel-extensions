/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel;

import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Reports the packaged extension version during agent auto-configuration. */
public final class VersionLogger implements AutoConfigurationCustomizerProvider {

    private static final Logger LOG = Logger.getLogger(VersionLogger.class.getName());

    @Override
    public void customize(AutoConfigurationCustomizer customizer) {
        LOG.log(Level.INFO, "bromo-otel-java-extension - version: {0}", extensionVersion());
    }

    private static String extensionVersion() {
        // The agent's extension class loader does not expose the JAR manifest through Package.
        String resource = "/META-INF/maven/dev.bromo/bromo-otel-java-extension/pom.properties";
        try (InputStream input = VersionLogger.class.getResourceAsStream(resource)) {
            if (input != null) {
                Properties properties = new Properties();
                properties.load(input);
                return properties.getProperty("version", "unknown");
            }
        } catch (IOException e) {
            LOG.log(Level.FINE, "Cannot read extension version", e);
        }
        return "unknown";
    }
}
