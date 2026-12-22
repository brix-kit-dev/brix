/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.infra.adapter.persistence.jpa.config.foreign;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** An entity of the test owner's on the outbox of another plugin, whose {@code data.storageId} is {@code mail}. */
@Entity(name = "MailOutboxRow")
@Table(name = "mail_outbox")
public class MailOutboxRow {

    @Id
    @Column(name = "message_id")
    private String messageId;

    @Column(name = "tenant_id", nullable = false)
    private Long tenantId;
}
