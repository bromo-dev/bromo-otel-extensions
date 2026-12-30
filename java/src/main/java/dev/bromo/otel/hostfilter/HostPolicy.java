/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.hostfilter;

import dev.bromo.otel.Constants.Http;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Which hosts an outbound HTTP call may carry trace headers to ({@code traceparent}, {@code tracestate},
 * {@code x-request-id}).
 *
 * <ul>
 *   <li><b>Neither list</b>: every host, as without this extension's filter.
 *   <li><b>Excluded hosts</b> (deny list): every host except these. For a service that calls a few partners.
 *   <li><b>Internal hosts</b> (allow list): only these. For a service where a missed partner must not leak.
 *   <li><b>Both</b>: only internal hosts, minus the excluded ones; excluded wins.
 * </ul>
 *
 * <p>A pattern is a host name ({@code api.partner.example}), an IP address, or {@code *.} plus a domain suffix
 * ({@code *.partner.example} matches {@code a.partner.example} and {@code a.b.partner.example}, not {@code partner.example}), or
 * {@code *} for every host. Matching ignores case. A pattern written as a URL or with a port is reduced to its host,
 * since the host is all that is compared.
 */
final class HostPolicy {

    static final HostPolicy ALLOW_ALL = new HostPolicy(Collections.emptyList(), Collections.emptyList());

    private final List<String> internal;
    private final List<String> excluded;

    private HostPolicy(List<String> internal, List<String> excluded) {
        this.internal = internal;
        this.excluded = excluded;
    }

    static HostPolicy of(List<String> internal, List<String> excluded) {
        return new HostPolicy(normalize(internal), normalize(excluded));
    }

    /** Whether nothing is filtered. */
    boolean allowsAll() {
        return internal.isEmpty() && excluded.isEmpty();
    }

    /**
     * Whether a call to {@code host} may carry trace headers. An unknown host counts as internal only without an allow
     * list.
     */
    boolean propagatesTo(String host) {
        if (allowsAll()) {
            return true;
        }
        String name = host == null ? "" : normalizeHost(host);
        if (name.isEmpty()) {
            return internal.isEmpty();
        }
        if (matchesAny(excluded, name)) {
            return false;
        }
        return internal.isEmpty() || matchesAny(internal, name);
    }

    List<String> internal() {
        return internal;
    }

    List<String> excluded() {
        return excluded;
    }

    @Override
    public String toString() {
        if (allowsAll()) {
            return "all hosts";
        }
        if (internal.isEmpty()) {
            return "all hosts except " + excluded;
        }
        return excluded.isEmpty() ? "only " + internal : "only " + internal + ", except " + excluded;
    }

    private static boolean matchesAny(List<String> patterns, String host) {
        for (String pattern : patterns) {
            boolean matches = pattern.equals(Http.ALL_HOSTS)
                    || (pattern.startsWith(Http.SUBDOMAIN) ? host.endsWith(pattern.substring(1)) : host.equals(pattern));
            if (matches) {
                return true;
            }
        }
        return false;
    }

    private static List<String> normalize(List<String> patterns) {
        return patterns == null
                ? Collections.<String>emptyList()
                : patterns.stream()
                        .filter(Objects::nonNull)
                        .map(HostPolicy::normalizeHost)
                        .filter(pattern -> !pattern.isEmpty())
                        .distinct()
                        .collect(Collectors.collectingAndThen(Collectors.toList(), Collections::unmodifiableList));
    }

    /** Lower case, without scheme, path, port, IPv6 brackets or a trailing dot. */
    static String normalizeHost(String value) {
        String host = value.trim().toLowerCase(Locale.ROOT);
        int scheme = host.indexOf(Http.SCHEME_SEPARATOR);
        if (scheme >= 0) {
            host = host.substring(scheme + Http.SCHEME_SEPARATOR.length());
        }
        int path = indexOfAny(host, '/', '?', '#');
        if (path >= 0) {
            host = host.substring(0, path);
        }
        if (host.startsWith("[")) {
            int end = host.indexOf(']');
            host = end > 0 ? host.substring(1, end) : host.substring(1);
        } else if (host.indexOf(':') == host.lastIndexOf(':') && host.indexOf(':') >= 0) {
            host = host.substring(0, host.indexOf(':'));
        }
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host;
    }

    private static int indexOfAny(String value, char... chars) {
        int first = -1;
        for (char c : chars) {
            int index = value.indexOf(c);
            if (index >= 0 && (first < 0 || index < first)) {
                first = index;
            }
        }
        return first;
    }
}
