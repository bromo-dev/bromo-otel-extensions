/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.http;

import dev.bromo.otel.Constants.Http;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** Shared normalization rules with a bounded set per processor or application class loader. */
public final class ClientRoutes {
    private static final Pattern LITERAL = Pattern.compile(Http.LITERAL_PATTERN);
    private static final Pattern HEX_ID = Pattern.compile(Http.HEX_ID_PATTERN);
    private static final Pattern PLACEHOLDER = Pattern.compile(Http.PLACEHOLDER_PATTERN);
    private static final Pattern SENSITIVE = Pattern.compile(Http.SENSITIVE_PATTERN);
    private final Set<String> routes = ConcurrentHashMap.newKeySet();
    private final int limit;

    public ClientRoutes() {
        this(Http.MAX_ROUTES);
    }

    ClientRoutes(int limit) {
        this.limit = limit;
    }

    public static boolean missing(String value) {
        if (value == null) return true;
        String path = value.trim();
        return path.isEmpty() || Http.WILDCARD_PATH.equals(path) || Http.UNKNOWN_PATH.equalsIgnoreCase(path)
                || Http.NO_PATH.equalsIgnoreCase(path);
    }

    public String resolve(String template, String url) {
        String route = missing(template) ? normalize(url, false) : normalize(template, true);
        return route != null && admit(route) ? route : null;
    }

    // Never retain full URLs. Keep previously admitted paths stable when the budget is exhausted.
    private boolean admit(String route) {
        if (routes.contains(route)) return true;
        synchronized (routes) {
            if (routes.size() >= limit) return routes.contains(route);
            routes.add(route);
            return true;
        }
    }

    private static String normalize(String url, boolean template) {
        if (url == null || url.isEmpty() || url.startsWith(Http.NETWORK_PATH)) return null;
        int start = 0;
        if (!template || !url.startsWith("/")) {
            int authority = url.regionMatches(true, 0, Http.HTTPS_SCHEME, 0, Http.HTTPS_SCHEME.length())
                    ? Http.HTTPS_SCHEME.length()
                    : url.regionMatches(true, 0, Http.HTTP_SCHEME, 0, Http.HTTP_SCHEME.length())
                    ? Http.HTTP_SCHEME.length() : -1;
            if (authority < 0) return null;
            start = authority;
            while (start < url.length() && Http.AUTHORITY_END.indexOf(url.charAt(start)) < 0) start++;
            if (start == authority) return null;
        }
        int end = start;
        while (end < url.length() && Http.PATH_END.indexOf(url.charAt(end)) < 0) {
            if (end - start >= Http.MAX_PATH_LENGTH) return null;
            end++;
        }
        StringBuilder result = new StringBuilder();
        boolean redact = false;
        for (String part : url.substring(start, end).split("/")) {
            if (part.isEmpty()) continue;
            boolean variable = template && PLACEHOLDER.matcher(part).matches();
            boolean literal = !redact && LITERAL.matcher(part).matches() && !HEX_ID.matcher(part).matches();
            result.append('/').append(variable || literal ? part : Http.REDACTED_ID);
            redact = literal && SENSITIVE.matcher(part).matches();
        }
        return result.length() == 0 ? "/" : result.toString();
    }
}
