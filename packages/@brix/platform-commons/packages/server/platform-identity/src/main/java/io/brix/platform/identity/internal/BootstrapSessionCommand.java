/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

/**
 * Command for opening a one-time BOOTSTRAP_SETUP session.
 *
 * <p>Contract 3.0.0 (standard-link queue item 39, 39g, D269): the command carries what the caller presented, a missing
 * or blank code too, and the owner refuses that as it refuses a wrong one, with
 * {@code platform-identity.bootstrap_setup_code_invalid}. It was an {@link IllegalArgumentException} of this record
 * before the owner was asked.</p>
 *
 * @param setupCode the setup code the operator presented, or {@code null} when the request named none
 */
public record BootstrapSessionCommand(String setupCode) {
}
