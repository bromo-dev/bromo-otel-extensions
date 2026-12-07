/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.hostfilter;

import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;

/**
 * Reads the host lists from the agent's configuration and wraps the configured propagators in
 * {@link HostFilteringPropagator}. Without either list, nothing is wrapped and propagation is as before.
 */
public final class HostFilteringCustomizerProvider implements AutoConfigurationCustomizerProvider {

    @Override
    public void customize(AutoConfigurationCustomizer customizer) {
        customizer.addPropagatorCustomizer((propagator, config) -> {
            HostPolicy policy = HostFiltering.configure(config);
            return policy.allowsAll() ? propagator : new HostFilteringPropagator(propagator);
        });
    }
}
