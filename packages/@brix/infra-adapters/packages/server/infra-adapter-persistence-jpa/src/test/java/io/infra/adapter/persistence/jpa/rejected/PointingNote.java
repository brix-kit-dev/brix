/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa.rejected;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/** Points to its parent through a table of its own, which Hibernate takes for a second table of the entity. */
@Entity(name = "PointingNote")
@Table(name = "linked_note")
public class PointingNote {

    @Id
    private Long id;

    @ManyToOne
    @JoinTable(name = "note_parent", joinColumns = @JoinColumn(name = "note_id"),
        inverseJoinColumns = @JoinColumn(name = "parent_id"))
    private PointingNote parent;
}
