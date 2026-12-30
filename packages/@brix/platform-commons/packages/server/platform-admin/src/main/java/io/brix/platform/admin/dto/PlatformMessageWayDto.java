/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.dto;

import java.time.OffsetDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.runtime.orchestrator.operational.RuntimeMessageView;

/**
 * One message and what the modules of this host did with it, without what it says (super-admin BRX-SA-OWNER-006).
 *
 * @param message the message
 * @param subscribers one for each module that takes it; empty when none does here
 * @author Brix Platform Team
 * @since 3.3.0
 */
public record PlatformMessageWayDto(PlatformMessageDto message, List<Subscriber> subscribers) {

    /**
     * Shows a way of the runtime's.
     *
     * @param way the runtime's way
     * @return what the console gets of it
     */
    public static PlatformMessageWayDto from(RuntimeMessageView.Way way) {
        return new PlatformMessageWayDto(PlatformMessageDto.from(way.message()), way.subscribers().stream()
            .map(each -> new Subscriber(each.moduleId(), each.handling().name(), PlatformMessageDto.time(each.at()),
                each.reasonCode(), each.attempts()))
            .toList());
    }

    /**
     * What a module did with the message.
     *
     * @param moduleId the module
     * @param handling what it did
     * @param at when, or {@code null}
     * @param reasonCode why it refused, parked or discarded it, or {@code null}
     * @param attempts how often it tried a message it parked
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Subscriber(String moduleId, String handling, OffsetDateTime at, String reasonCode, int attempts) {
    }
}
