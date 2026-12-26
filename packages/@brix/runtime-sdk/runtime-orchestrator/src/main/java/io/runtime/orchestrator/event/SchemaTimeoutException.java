/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

/**
 * A call had no more time while a schema's check of its request, its answer or a message still ran. The mistake is the
 * schema's: the message says at which pattern or keyword of it the check was, and holds nothing of what it checked.
 *
 * @author Runtime SDK Team
 * @since 3.3.0
 */
public final class SchemaTimeoutException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param at the pattern or the keyword of the schema that the check was at
     */
    public SchemaTimeoutException(String at) {
        super("the call's time was up while the check was at the schema's " + at, null, false, false);
    }
}
