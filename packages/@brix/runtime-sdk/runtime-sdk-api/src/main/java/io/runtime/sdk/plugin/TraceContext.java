/*
 * Copyright 2026 Runtime SDK Authors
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
package io.runtime.sdk.plugin;

import java.util.Objects;

/**
 * W3C trace context of an invocation.
 *
 * @param traceparent W3C {@code traceparent}
 * @param tracestate W3C {@code tracestate}, or {@code null}
 * @since 3.2.0
 */
public record TraceContext(String traceparent, String tracestate) {

    public TraceContext {
        Objects.requireNonNull(traceparent, "traceparent must not be null");
        if (traceparent.isBlank()) {
            throw new IllegalArgumentException("traceparent must not be blank");
        }
    }

    /**
     * Returns the trace id, which log lines and error answers name and an audit record may keep.
     *
     * @return the second field of {@code traceparent}: 32 hex digits
     * @since 3.4.0
     */
    public String traceId() {
        String[] fields = traceparent.split("-");
        return fields.length > 1 ? fields[1] : traceparent;
    }
}
