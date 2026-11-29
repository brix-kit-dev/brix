/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import org.springframework.data.repository.Repository;

/** A plugin repository that carries the container's @Repository stereotype: forbidden (root BRX-RS-DATA-025). */
@org.springframework.stereotype.Repository
public interface StereotypedOrders extends Repository<Object, String> {
}
