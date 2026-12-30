/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.http;

import dev.bromo.otel.Constants.Http;
import dev.bromo.otel.Constants.Instrumentation;
import java.lang.reflect.Method;
import java.net.URI;

/** Resolve public APIs once in the application's class loader, including for non-public request types. */
public final class SpringClientTags {
    private static final ClientRoutes ROUTES = new ClientRoutes();
    private static final Method VALUE;
    private static final Method CREATE;
    private static final Method CARRIER;
    private static final Method URI_GETTER;

    static {
        try {
            Class<?> tag = Class.forName(Instrumentation.KEY_VALUE);
            VALUE = tag.getMethod(Instrumentation.GET_VALUE);
            CREATE = tag.getMethod(Instrumentation.OF, String.class, String.class);
            CARRIER = Class.forName(Instrumentation.SPRING_CONTEXT)
                    .getMethod(Instrumentation.GET_CARRIER);
            URI_GETTER = Class.forName(Instrumentation.HTTP_REQUEST).getMethod(Instrumentation.GET_URI);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private SpringClientTags() {}

    public static Object resolve(Object context, Object tag) throws ReflectiveOperationException {
        if (tag == null || !ClientRoutes.missing((String) VALUE.invoke(tag))) return tag;
        Object request = CARRIER.invoke(context);
        if (request == null) return tag;
        URI uri = (URI) URI_GETTER.invoke(request);
        if (uri == null) return tag;
        String route = ROUTES.resolve(null, uri.toString());
        return route == null ? tag : CREATE.invoke(null, Http.URI_TAG, route);
    }
}
