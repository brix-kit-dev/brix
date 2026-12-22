/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa.rejected;

import java.util.Set;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;

/** Links its rows through a table of its own, whose mapping has no place for a tenant. */
@Entity(name = "LinkingNote")
@Table(name = "linked_note")
public class LinkingNote {

    @Id
    private Long id;

    @ManyToMany
    @JoinTable(name = "note_link")
    private Set<LinkingNote> related;
}
