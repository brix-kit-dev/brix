/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A plugin entity whose table has a name and nothing else: allowed (root BRX-RS-DATA-024). */
@Entity
@Table(name = "invoice")
public class PlainInvoice {
}
