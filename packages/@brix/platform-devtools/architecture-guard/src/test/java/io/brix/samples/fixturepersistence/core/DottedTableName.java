/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A plugin entity whose table name carries a schema: forbidden (root BRX-RS-DATA-037). */
@Entity
@Table(name = "billing.invoice")
public class DottedTableName {
}
