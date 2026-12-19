/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

/**
 * The owner refuses a setup link: there is none, or it is wrong, has run out or is used up. Contract 1.1.0 gave the
 * refusal this type, so that a caller tells it from whatever else throws an {@code IllegalArgumentException}, which it
 * was before and still is (standard-link plan point 45c-4, D289).
 *
 * @author Brix Platform Team
 * @since 3.3.0
 */
public final class SetupLinkRefusedException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the refusal.
     *
     * @param message why, without the link
     */
    public SetupLinkRefusedException(String message) {
        super(message);
    }
}
