/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import io.runtime.orchestrator.operational.RuntimeMessageView;

/**
 * What one message says, without the values the runtime does not show (root BRX-RS-HOST-025, SECURITY-009).
 *
 * @param messageId the message's number
 * @param parts the payload as JSON text in pieces, to show as they are
 * @author Brix Platform Team
 * @since 3.3.0
 */
public record PlatformMessagePayloadDto(String messageId, List<Part> parts) {

    /**
     * Shows a content of the runtime's.
     *
     * @param content the runtime's content
     * @return what the console gets of it
     */
    public static PlatformMessagePayloadDto from(RuntimeMessageView.Content content) {
        return new PlatformMessagePayloadDto(content.message().messageId(),
            content.parts().stream().map(each -> new Part(each.text(), each.masked())).toList());
    }

    /** Names no value: a payload is written to no log. */
    @Override
    public String toString() {
        return "PlatformMessagePayloadDto[messageId=" + messageId + ", parts=" + parts.size() + "]";
    }

    /**
     * A piece of the payload: text, or a value that is not shown.
     *
     * @param text JSON to show as it is, or {@code null}
     * @param masked why the value here is not shown, or {@code null} for text
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Part(String text, String masked) {

        /** Names no value. */
        @Override
        public String toString() {
            return masked == null ? "Part[text]" : "Part[masked=" + masked + "]";
        }
    }
}
