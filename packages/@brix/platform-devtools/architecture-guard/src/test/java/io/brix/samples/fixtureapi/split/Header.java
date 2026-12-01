/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.split;

/**
 * A type of the same package, in one module or another depending on what the test imports.
 *
 * @param title the title
 */
public record Header(String title) {
}
