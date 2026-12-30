/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.requestid;

import dev.bromo.otel.Constants.RequestId;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigurablePropagatorProvider;

/**
 * Makes {@link XRequestIdPropagator} selectable by name, like the agent's own propagators:
 *
 * <pre>
 * -javaagent:opentelemetry-javaagent.jar
 * -Dotel.javaagent.extensions=bromo-otel-java-extension.jar
 * -Dotel.propagators=tracecontext,xrequestid
 * </pre>
 */
public final class XRequestIdPropagatorProvider implements ConfigurablePropagatorProvider {

    @Override
    public TextMapPropagator getPropagator(ConfigProperties config) {
        return new XRequestIdPropagator();
    }

    @Override
    public String getName() {
        return RequestId.PROPAGATOR;
    }
}
