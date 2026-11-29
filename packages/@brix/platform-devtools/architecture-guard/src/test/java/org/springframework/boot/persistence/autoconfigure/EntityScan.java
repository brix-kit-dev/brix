/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.springframework.boot.persistence.autoconfigure;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Spring Boot 4's @EntityScan in the guard's fixtures, under its real name: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface EntityScan {

    String[] basePackages() default {};
}
