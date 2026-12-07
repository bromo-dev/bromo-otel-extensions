/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

/**
 * {@code x-request-id} propagation: the {@code xrequestid} propagator
 * ({@code otel.propagators=tracecontext,xrequestid}) carries the request id under its own header on every channel the
 * agent instruments, and holds it in process as the baggage entry {@code request_id}.
 */
package dev.bromo.otel.requestid;
