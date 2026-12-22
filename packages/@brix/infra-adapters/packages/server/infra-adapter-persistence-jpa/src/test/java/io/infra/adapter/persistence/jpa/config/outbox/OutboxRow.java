/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa.config.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** The test owner's outbox as an entity with a tenant, which every other check of a tenant table lets through. */
@Entity(name = "OutboxRow")
@Table(name = "test_owner_outbox")
public class OutboxRow {

    @Id
    @Column(name = "message_id")
    private String messageId;

    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;
}
