/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.springframework.context.annotation;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Spring's @ComponentScan in the guard's fixtures, under its real name and nested filter: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface ComponentScan {

    String[] basePackages() default {};

    Filter[] excludeFilters() default {};

    /** Stands in for the nested filter annotation. */
    @Retention(RetentionPolicy.RUNTIME)
    @interface Filter {

        Class<?>[] classes() default {};
    }
}
