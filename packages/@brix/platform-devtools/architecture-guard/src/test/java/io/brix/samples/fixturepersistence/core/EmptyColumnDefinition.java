/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A plugin entity that writes {@code columnDefinition = ""}: the same as the default, yet written, and a class is judged
 * by what it writes (root 3.5.0 DATA-024 items 5 and 7, D207).
 */
@Entity
@Table(name = "note")
public class EmptyColumnDefinition {

    @Id
    private String id;

    @Column(name = "text", columnDefinition = "")
    private String text;
}
