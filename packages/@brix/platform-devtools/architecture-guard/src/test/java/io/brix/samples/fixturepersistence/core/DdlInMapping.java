/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A plugin entity that writes DDL into its whitelisted annotations, which root 3.5.0 DATA-024 item 5 refuses (D207): a
 * comment and a fragment on {@code @Table}, a column type, a fragment and a comment on {@code @Column}, a column type on
 * {@code @JoinColumn}, and nested, a fragment on {@code @Index} and a foreign key's definition on {@code @ForeignKey}.
 * The migration holds them.
 */
@Entity
@Table(name = "document", comment = "documents", options = "with (fillfactor = 70)",
    indexes = @Index(name = "document_kind", columnList = "kind", options = "where kind is not null"))
public class DdlInMapping {

    @Id
    private String id;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "body", columnDefinition = "jsonb")
    private String body;

    @Column(name = "kind", options = "default 'draft'", comment = "the document's kind")
    private String kind;

    @ManyToOne
    @JoinColumn(name = "parent_id", columnDefinition = "varchar(64)",
        foreignKey = @ForeignKey(name = "document_parent", foreignKeyDefinition = "foreign key (parent_id) references document"))
    private DdlInMapping parent;
}
