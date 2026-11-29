/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.hibernate.annotations;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Hibernate's @JdbcTypeCode in the guard's fixtures, under its real name: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface JdbcTypeCode {

    int value();
}
