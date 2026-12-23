/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.brix.platform.common.dto;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import io.brix.platform.common.exception.PlatformErrorCode;

/**
 * The error answer of the host's Spring MVC controllers and of the HTTP Dispatcher for a request it cannot give to an
 * endpoint:
 *
 * <pre>{@code
 * {"success": false, "code": "PLATFORM-B-001", "message": "Target resource not found",
 *  "timestamp": "2026-01-04T10:00:00Z"}
 * }</pre>
 *
 * <p>An endpoint answers with its own type, and with the runtime's error envelope when it fails.</p>
 */
@JsonPropertyOrder({"success", "code", "message", "timestamp"})
public final class ApiResponse {

    private final String code;
    private final String message;
    private final Instant timestamp = Instant.now();

    private ApiResponse(String code, String message) {
        this.code = code;
        this.message = message;
    }

    /**
     * An error answer.
     *
     * @param errorCode what went wrong
     * @param message the words for the caller
     * @return the answer
     */
    public static ApiResponse failure(PlatformErrorCode errorCode, String message) {
        return new ApiResponse(errorCode.getCode(), message);
    }

    /** Always {@code false}: a call that succeeds is answered by its endpoint. */
    public boolean isSuccess() {
        return false;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }

    public Instant getTimestamp() {
        return timestamp;
    }
}
