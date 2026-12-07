/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.hostfilter;

import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.context.propagation.TextMapSetter;
import java.util.Collection;

/** The configured propagators, writing nothing on a call {@link HostFiltering} marked; extraction is unchanged. */
final class HostFilteringPropagator implements TextMapPropagator {

    private final TextMapPropagator delegate;

    HostFilteringPropagator(TextMapPropagator delegate) {
        this.delegate = delegate;
    }

    @Override
    public Collection<String> fields() {
        return delegate.fields();
    }

    @Override
    public <C> void inject(Context context, C carrier, TextMapSetter<C> setter) {
        if (HostFiltering.isSuppressed(context)) {
            return;
        }
        delegate.inject(context, carrier, setter);
    }

    @Override
    public <C> Context extract(Context context, C carrier, TextMapGetter<C> getter) {
        return delegate.extract(context, carrier, getter);
    }

    @Override
    public String toString() {
        return "HostFilteringPropagator{" + delegate + "}";
    }
}
