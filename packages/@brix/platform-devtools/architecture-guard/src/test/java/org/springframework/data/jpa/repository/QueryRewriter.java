/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.springframework.data.jpa.repository;

/** Stands in for Spring Data JPA's query rewriter and its default, under their real names. */
public interface QueryRewriter {

    /** Stands in for the rewriter that changes nothing, @Query's default. */
    final class IdentityQueryRewriter implements QueryRewriter {
    }
}
