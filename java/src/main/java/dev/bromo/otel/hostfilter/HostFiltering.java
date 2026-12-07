/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.hostfilter;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.ContextKey;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import java.util.Collections;
import java.util.List;
import java.util.logging.Logger;

/**
 * Keeps trace headers off HTTP calls to hosts outside the service, such as partners that sign or validate requests. The
 * agent has no setting for this, so the extension does it in two steps, both through the agent's extension points:
 *
 * <ol>
 *   <li>When an HTTP client call starts, {@link HostFilteringInstrumenterCustomizerProvider} checks the call's
 *       {@code server.address} against the {@link HostPolicy} and, for a host that must not receive trace headers,
 *       marks the call's context.
 *   <li>{@link HostFilteringPropagator}, wrapped around the configured propagators, writes nothing for a marked
 *       context: no {@code traceparent}, {@code tracestate} or {@code x-request-id}.
 * </ol>
 *
 * <p>The client span is still recorded, so the call shows in the APM; the partner simply receives no trace headers.
 * Configured with {@code bromo.otel.propagation.excluded-hosts} and {@code bromo.otel.propagation.internal-hosts}
 * ({@code BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS}, {@code BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS}), comma-separated.
 */
final class HostFiltering {

    static final String EXCLUDED_HOSTS = "bromo.otel.propagation.excluded-hosts";
    static final String INTERNAL_HOSTS = "bromo.otel.propagation.internal-hosts";

    private static final ContextKey<Boolean> SUPPRESSED = ContextKey.named("bromo-trace-headers-suppressed");
    private static final AttributeKey<String> SERVER_ADDRESS = AttributeKey.stringKey("server.address");
    private static final Logger LOG = Logger.getLogger(HostFiltering.class.getName());

    private static volatile HostPolicy policy = HostPolicy.ALLOW_ALL;
    private static volatile boolean announced;

    private HostFiltering() {}

    /** Reads the policy from the agent's configuration; says once which hosts get trace headers. */
    static HostPolicy configure(ConfigProperties config) {
        HostPolicy configured = HostPolicy.of(list(config, INTERNAL_HOSTS), list(config, EXCLUDED_HOSTS));
        policy = configured;
        if (!announced) {
            announced = true;
            LOG.info("bromo-otel-java-extension: HTTP trace headers go to " + configured);
        }
        return configured;
    }

    static HostPolicy policy() {
        return policy;
    }

    static void use(HostPolicy configured) {
        policy = configured;
    }

    /** At the start of an HTTP client call: marks the context when the target host must not receive trace headers. */
    static Context onClientStart(Context context, Attributes startAttributes) {
        HostPolicy current = policy;
        if (current.allowsAll() || context == null) {
            return context;
        }
        try {
            String host = startAttributes == null ? null : startAttributes.get(SERVER_ADDRESS);
            if (!current.propagatesTo(host)) {
                return context.with(SUPPRESSED, Boolean.TRUE);
            }
            // Decided per call: a call made within a filtered one (from its callback, say) does not inherit the mark.
            return isSuppressed(context) ? context.with(SUPPRESSED, Boolean.FALSE) : context;
        } catch (RuntimeException e) {
            return context;
        }
    }

    static boolean isSuppressed(Context context) {
        return context != null && Boolean.TRUE.equals(context.get(SUPPRESSED));
    }

    private static List<String> list(ConfigProperties config, String name) {
        try {
            return config.getList(name);
        } catch (RuntimeException e) {
            LOG.warning("bromo-otel-java-extension: cannot read " + name + ": " + e.getMessage());
            return Collections.emptyList();
        }
    }
}
