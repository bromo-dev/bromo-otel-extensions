/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.hostfilter;

import io.opentelemetry.instrumentation.api.incubator.instrumenter.InstrumenterCustomizer;
import io.opentelemetry.instrumentation.api.incubator.instrumenter.InstrumenterCustomizer.InstrumentationType;
import io.opentelemetry.instrumentation.api.incubator.instrumenter.InstrumenterCustomizerProvider;
import io.opentelemetry.instrumentation.api.instrumenter.ContextCustomizer;

/**
 * Hooks every HTTP client the agent instruments (RestTemplate and RestClient through their HTTP libraries, Feign,
 * OkHttp, Apache HttpClient, the JDK clients, WebClient): when a call starts, {@link HostFiltering} decides from its
 * {@code server.address} whether it may carry trace headers. gRPC and messaging are not filtered.
 *
 * <p>The instrumenter customizer is an incubating agent API: re-run {@code mvn verify} (the integration tests attach the agent)
 * after every agent upgrade.
 */
public final class HostFilteringInstrumenterCustomizerProvider implements InstrumenterCustomizerProvider {

    @Override
    public void customize(InstrumenterCustomizer customizer) {
        if (customizer.hasType(InstrumentationType.HTTP_CLIENT)) {
            ContextCustomizer<Object> marker =
                    (context, request, startAttributes) -> HostFiltering.onClientStart(context, startAttributes);
            customizer.addContextCustomizer(marker);
        }
    }
}
