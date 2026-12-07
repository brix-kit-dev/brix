/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturereflection.server;

/** A plugin class that loads a JDBC driver by its name, which no dependency rule sees: forbidden (root A-2). */
public final class LoadsDriverByName {

    public Object driver() throws ClassNotFoundException {
        return Class.forName("org.postgresql.Driver");
    }
}
