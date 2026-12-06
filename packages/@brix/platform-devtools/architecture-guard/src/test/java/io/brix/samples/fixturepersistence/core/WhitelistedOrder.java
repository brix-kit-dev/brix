/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.ConstraintMode;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * A plugin entity mapped only with what DATA-024 whitelists, read with D186: allowed. Its key comes from the application,
 * its JSON column from {@code @JdbcTypeCode(SqlTypes.JSON)}, its long text from {@code length = Integer.MAX_VALUE}; the
 * defaults of the annotations it uses (a join column's foreign key, a fetch type, the column members that would write
 * DDL) belong to those annotations.
 */
@Entity
@Table(name = "orders")
public class WhitelistedOrder {

    @Id
    private String id;

    @Version
    private long version;

    @Column(name = "status")
    @Enumerated(EnumType.STRING)
    private Status status;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parent_id", foreignKey = @ForeignKey(ConstraintMode.NO_CONSTRAINT))
    private WhitelistedOrder parent;

    @OneToMany(mappedBy = "parent", cascade = CascadeType.ALL)
    @OrderBy("id")
    private List<WhitelistedOrder> lines;

    @JdbcTypeCode(SqlTypes.JSON)
    private String attributes;

    @Column(name = "notes", length = Integer.MAX_VALUE)
    private String notes;

    @PrePersist
    void beforeInsert() {
    }

    /** The order's status. */
    public enum Status {
        OPEN, CLOSED
    }
}
