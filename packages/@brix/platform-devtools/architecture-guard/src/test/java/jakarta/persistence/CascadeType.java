/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.persistence;

/** Stands in for Jakarta Persistence's CascadeType in the guard's fixtures, under its real name: the guard does not depend on it. */
public enum CascadeType {
    ALL, PERSIST, MERGE, REMOVE, REFRESH, DETACH
}
