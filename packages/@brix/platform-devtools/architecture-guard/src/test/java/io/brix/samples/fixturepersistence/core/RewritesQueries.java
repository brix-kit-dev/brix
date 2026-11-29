/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturepersistence.core;

import org.springframework.data.jpa.repository.QueryRewriter;

/** A plugin's own query rewriter, which changes JPQL at run time: outside the whitelist (root BRX-RS-DATA-024). */
public final class RewritesQueries implements QueryRewriter {
}
