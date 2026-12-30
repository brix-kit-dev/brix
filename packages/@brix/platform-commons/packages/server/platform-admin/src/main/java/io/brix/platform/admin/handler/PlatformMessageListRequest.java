/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

/**
 * Which messages the platform console lists. The runtime has checked it against
 * {@code platform-admin/platform-message-list-request} before the handler runs; a member it does not hold was left out
 * and leaves no message out.
 *
 * @param messageType messages of this type
 * @param status messages that have come this far
 * @param messageId the message with this number
 * @param writtenBefore messages written to their outbox before this time, ISO-8601 with an offset
 * @param olderThan where the page before this one ended, as its answer gave it
 * @author Brix Platform Team
 * @since 3.3.0
 */
public record PlatformMessageListRequest(
        String messageType,
        String status,
        String messageId,
        String writtenBefore,
        String olderThan) {
}
