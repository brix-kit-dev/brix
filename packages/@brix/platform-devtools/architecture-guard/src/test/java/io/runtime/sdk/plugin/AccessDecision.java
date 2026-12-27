/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.plugin;

import java.util.Set;

/** Stand-in for what the runtime found the caller allowed to do, under its real name: the guard does not depend on the SDK. */
public record AccessDecision(Set<String> permissions) {
}
