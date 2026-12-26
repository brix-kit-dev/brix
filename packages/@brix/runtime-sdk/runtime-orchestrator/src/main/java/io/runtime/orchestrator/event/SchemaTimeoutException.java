/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import com.networknt.schema.SchemaException;

/**
 * A call had no more time while a schema's check of its request, its answer or a message still ran. The message says at
 * which pattern or keyword of the schema the check was, and holds nothing of what it checked. Either the schema is slow
 * to check, or the call had hardly any time left when the check began.
 *
 * <p>It is one of the library's own exceptions, which pass through its validators as they are. Any other one they log
 * as an error first, with the place in the request, where a name may be the caller's.</p>
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class SchemaTimeoutException extends SchemaException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param at the pattern or the keyword of the schema that the check was at
     */
    public SchemaTimeoutException(String at) {
        super("the call's time was up while the check was at the schema's " + at);
    }

    /** Takes no stack: the message says where the check was, and many calls may end so at once. */
    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
