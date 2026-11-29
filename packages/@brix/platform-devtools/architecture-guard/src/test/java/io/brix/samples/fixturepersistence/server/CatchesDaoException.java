/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.server;

import org.springframework.dao.DataIntegrityViolationException;

/** A plugin class whose only use of Spring DAO is to catch its exception type: forbidden (root BRX-RS-DATA-042). */
public final class CatchesDaoException {

    /**
     * Runs a write and tells a duplicate apart by the exception type.
     *
     * @param write the write
     * @return false when the write broke a unique constraint
     */
    public boolean save(Runnable write) {
        try {
            write.run();
            return true;
        } catch (DataIntegrityViolationException duplicate) {
            return false;
        }
    }
}
