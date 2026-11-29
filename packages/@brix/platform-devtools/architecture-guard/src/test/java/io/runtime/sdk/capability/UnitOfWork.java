/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.capability;

import java.util.function.Supplier;

/** Stand-in for the SDK's unit of work, under its real name: the guard does not depend on the SDK. */
public interface UnitOfWork {

    <T> T required(Supplier<T> work);
}
