/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.runtime.sdk.query;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Stand-in for the SDK's mark on generated contract types, under its real name and with its runtime retention: the
 * schema a request or result type was generated from.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ContractSchema {

    /**
     * The schema's id.
     *
     * @return a {@code brix://schemas/<plugin>/<name>/<version>} reference
     */
    String value();
}
