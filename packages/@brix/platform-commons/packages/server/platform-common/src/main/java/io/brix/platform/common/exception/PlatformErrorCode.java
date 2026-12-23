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
package io.brix.platform.common.exception;

/**
 * What can be wrong with a request that no endpoint answers: a code and the words for the caller, which the host's
 * error answer ({@code ApiResponse}) carries. The codes and messages of an endpoint are its owner's.
 */
public enum PlatformErrorCode {

    INVALID_PARAMETER("PLATFORM-V-001", "Invalid request parameter"),
    /**
     * The request's body is larger than the host takes, as brix.runtime-shell.max-request-body-size or a controller
     * says.
     */
    REQUEST_TOO_LARGE("PLATFORM-V-002", "Request body too large"),
    /**
     * The request's body did not arrive in the time the host waits for it, as brix.runtime-shell.request-body-timeout
     * says.
     */
    REQUEST_TIMEOUT("PLATFORM-V-003", "Request body not received in time"),
    RESOURCE_NOT_FOUND("PLATFORM-B-001", "Target resource not found"),
    DUPLICATED_OPERATION("PLATFORM-B-002", "Duplicate operation"),
    INTERNAL_ERROR("PLATFORM-S-001", "Internal system error"),
    UNAUTHORIZED("AUTH-A-001", "Unauthorized"),
    FORBIDDEN("AUTH-A-006", "Access forbidden"),
    RATE_LIMIT_EXCEEDED("GATEWAY-B-002", "Request rate limit exceeded"),
    /** A required capability was not registered during startup. */
    CAPABILITY_UNAVAILABLE("CAPABILITY-S-001", "Required capability is unavailable");

    private final String code;
    private final String message;

    PlatformErrorCode(String code, String message) {
        this.code = code;
        this.message = message;
    }

    public String getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
