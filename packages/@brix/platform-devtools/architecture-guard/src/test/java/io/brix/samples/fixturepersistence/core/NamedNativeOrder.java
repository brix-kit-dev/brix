/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.Entity;
import jakarta.persistence.NamedNativeQuery;

/** A plugin entity that names a native query: forbidden (root BRX-RS-DATA-025). */
@Entity
@NamedNativeQuery(name = "Order.raw", query = "select * from orders")
public class NamedNativeOrder {
}
