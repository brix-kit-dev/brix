/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.springframework.data.repository.query;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Spring Data's @Param in the guard's fixtures, under its real name: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Param {

    String value();
}
