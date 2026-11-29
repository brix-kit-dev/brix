/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.Entity;
import jakarta.persistence.JoinTable;

/** A plugin entity whose join table names a schema: forbidden (root BRX-RS-DATA-037). */
@Entity
public class JoinTableInSchema {

    @JoinTable(name = "invoice_line", schema = "billing")
    private Object lines;
}
