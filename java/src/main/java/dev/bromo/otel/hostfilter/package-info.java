/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

/**
 * Keeps trace headers off HTTP calls to partner hosts. {@code bromo.otel.propagation.excluded-hosts} (deny list) and
 * {@code bromo.otel.propagation.internal-hosts} (allow list) decide which hosts may receive {@code traceparent},
 * {@code tracestate} and {@code x-request-id}; without either, every host does. Independent of
 * {@link dev.bromo.otel.requestid}: it filters whatever propagators are configured.
 */
package dev.bromo.otel.hostfilter;
