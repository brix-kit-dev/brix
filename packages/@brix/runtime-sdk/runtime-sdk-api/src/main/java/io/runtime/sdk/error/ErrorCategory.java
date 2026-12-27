/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.error;

import io.runtime.sdk.annotation.Since;

/**
 * What kind of failure an {@link ErrorCode} is, independent of any transport (root BRX-RS-ERROR-018). The runtime
 * answers each with its protocol's status (root BRX-RS-ERROR-019); over HTTP:
 * {@link #INVALID} 400, {@link #DENIED} 403, {@link #NOT_FOUND} 404, {@link #CONFLICT} and {@link #ABORTED} 409,
 * {@link #UNAVAILABLE} 503, {@link #DEADLINE_EXCEEDED} 504 and {@link #INTERNAL} 500. A command handler that fails with
 * a code of {@link #INVALID}, {@link #DENIED}, {@link #NOT_FOUND} or {@link #CONFLICT} rejects the command; with a code
 * of any other category the command is tried again (root BRX-RS-MESSAGE-030), and so it is when a persistence failure of
 * such a category is the cause of the error (standard-link plan §11.1, item 17 of the 22, D413). A later minor version
 * may add categories.
 *
 * @since 3.3.0
 */
@Since("3.3.0")
public enum ErrorCategory {

    /** The request is not valid: the caller must change it. */
    INVALID,
    /** The caller may not do this. */
    DENIED,
    /** What the request names does not exist, or the caller may not know that it does. */
    NOT_FOUND,
    /**
     * The request conflicts with the current state, such as a duplicate or a state that does not allow it: the same
     * request fails again until that state changes.
     */
    CONFLICT,
    /**
     * A concurrent change got in the way, such as another write to the same row first or a lock that was not free in
     * time: the work was abandoned, and the same request may succeed when tried again. It answers like
     * {@link #CONFLICT}, but a command that fails with it is tried again, not rejected (standard-link plan queue item
     * 35, D221).
     */
    ABORTED,
    /** A dependency is not available now; the same request may succeed later. */
    UNAVAILABLE,
    /** The work did not finish before its deadline. */
    DEADLINE_EXCEEDED,
    /** The failure is the platform's or the plugin's own; the caller cannot fix it. */
    INTERNAL
}
