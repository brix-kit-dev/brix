/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.Entity;
import jakarta.persistence.SecondaryTable;
import jakarta.persistence.SecondaryTables;

/** A plugin entity whose nested secondary table names a schema: forbidden (root BRX-RS-DATA-037). */
@Entity
@SecondaryTables({@SecondaryTable(name = "invoice_extra", schema = "billing")})
public class SecondaryTableInSchema {
}
