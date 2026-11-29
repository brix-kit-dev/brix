/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.persistence;

/** Stands in for Jakarta Persistence's entity manager in the guard's fixtures, under its real name. */
public interface EntityManager {

    Object createNativeQuery(String sql);
}
