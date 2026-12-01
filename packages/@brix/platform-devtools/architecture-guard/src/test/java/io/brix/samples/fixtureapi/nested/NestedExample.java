/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixtureapi.nested;

import org.springframework.data.domain.Page;

/** An api type whose own annotations are allowed, but whose nested annotation names a Spring Data type. */
@Described(examples = @Example(type = Page.class))
public final class NestedExample {
}
