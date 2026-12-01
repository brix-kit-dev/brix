/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.split;

/**
 * An api type that carries {@link Header}: its own module's when the test imports both, another module's otherwise.
 *
 * @param header the header
 * @param body the body
 */
public record Letter(Header header, String body) {
}
