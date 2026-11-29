/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.springframework.dao;

/** Stands in for a Spring DAO exception in the guard's fixtures, under its real name: the guard does not depend on it. */
public class DataIntegrityViolationException extends RuntimeException {

    private static final long serialVersionUID = 1L;
}
