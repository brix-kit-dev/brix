/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A plugin entity that maps a column with a Hibernate type code other than JSON: forbidden (root BRX-RS-DATA-024). */
@Entity
public class VarcharDocument {

    @Id
    private String id;

    @JdbcTypeCode(SqlTypes.VARCHAR)
    private String body;
}
