/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.springframework.data.jpa.repository;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Spring Data JPA's @Query in the guard's fixtures, under its real name, attributes and default query rewriter: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Query {

    String value() default "";

    String countQuery() default "";

    boolean nativeQuery() default false;

    Class<? extends QueryRewriter> queryRewriter() default QueryRewriter.IdentityQueryRewriter.class;
}
