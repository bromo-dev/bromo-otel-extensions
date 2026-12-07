/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The cases every implementation shares, in ../testdata (the directory is passed in by the build). */
public final class TestData {

    private TestData() {}

    public static JsonNode read(String name) {
        Path file = Path.of(System.getProperty("testdata.dir", "../testdata")).resolve(name);
        try {
            return new ObjectMapper().readTree(file.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }

    public static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }

    /** A JSON string, or null for JSON null. */
    public static String text(JsonNode value) {
        return value == null || value.isNull() ? null : value.asText();
    }
}
