/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.springframework.data.jpa.repository;

import jakarta.persistence.LockModeType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Spring Data JPA's @Lock in the guard's fixtures, under its real name: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Lock {

    LockModeType value();
}
