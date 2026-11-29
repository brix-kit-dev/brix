/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.springframework.data.jpa.repository.config;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Spring Data JPA's @EnableJpaRepositories in the guard's fixtures, under its real name: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface EnableJpaRepositories {

    String[] basePackages() default {};
}
