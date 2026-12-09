/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event.conformance;

import java.lang.reflect.Executable;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Finds a JSON mapper handed to what writes, carries or reads a payload: only the platform's payload codec writes
 * and reads payloads, so no host's mapper may reach them (standard-link plan D233).
 */
public final class PayloadWiring {

    private static final List<String> MAPPERS = List.of("tools.jackson.databind.ObjectMapper",
        "tools.jackson.databind.json.JsonMapper", "tools.jackson.databind.ObjectReader",
        "tools.jackson.databind.ObjectWriter");

    private PayloadWiring() {
    }

    /**
     * Lists every constructor and method parameter of the types and of their nested types that takes a mapper,
     * directly or through a provider, a supplier or another generic type.
     *
     * @param types the types
     * @return each such parameter; empty when none takes a mapper
     */
    public static List<String> mappersTakenBy(Class<?>... types) {
        List<String> found = new ArrayList<>();
        for (Class<?> type : types) {
            mappers(type, found);
        }
        return found;
    }

    private static void mappers(Class<?> type, List<String> found) {
        Stream.concat(Stream.of(type.getDeclaredConstructors()), Stream.of(type.getDeclaredMethods()))
            .forEach(executable -> mappers(executable, found));
        for (Class<?> nested : type.getDeclaredClasses()) {
            mappers(nested, found);
        }
    }

    private static void mappers(Executable executable, List<String> found) {
        for (Type parameter : executable.getGenericParameterTypes()) {
            String name = parameter.getTypeName();
            if (MAPPERS.stream().anyMatch(name::contains)) {
                found.add(executable.getDeclaringClass().getSimpleName() + "." + executable.getName() + "(" + name + ")");
            }
        }
    }
}
