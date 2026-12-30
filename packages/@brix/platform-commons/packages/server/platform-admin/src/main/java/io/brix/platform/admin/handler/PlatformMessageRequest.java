/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

/**
 * Asks for one message, which the path names.
 *
 * @param messageId the message's number
 * @author Brix Platform Team
 * @since 3.3.0
 */
public record PlatformMessageRequest(String messageId) {
}
