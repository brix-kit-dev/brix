/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A plugin entity whose whitelisted {@code @Table} carries a check constraint, which DATA-024 does not list: the nested
 * annotation is outside the whitelist.
 */
@Entity
@Table(name = "invoice", check = @CheckConstraint(constraint = "amount > 0"))
public class CheckedInvoice {

    @Id
    private String id;
}
