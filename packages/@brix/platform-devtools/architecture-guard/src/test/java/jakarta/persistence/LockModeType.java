/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.persistence;

/** Stands in for Jakarta Persistence's LockModeType in the guard's fixtures, under its real name: the guard does not depend on it. */
public enum LockModeType {
    READ, WRITE, OPTIMISTIC, OPTIMISTIC_FORCE_INCREMENT, PESSIMISTIC_READ, PESSIMISTIC_WRITE, PESSIMISTIC_FORCE_INCREMENT, NONE
}
