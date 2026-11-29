/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.persistence;

/** Stands in for Jakarta Persistence's EntityNotFoundException in the guard's fixtures, under its real name: the guard does not depend on it. */
public class EntityNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;
}
