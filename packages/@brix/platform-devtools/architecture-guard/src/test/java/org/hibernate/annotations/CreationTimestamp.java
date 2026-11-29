/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package org.hibernate.annotations;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Hibernate's @CreationTimestamp in the guard's fixtures, under its real name and default: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface CreationTimestamp {

    SourceType source() default SourceType.VM;
}
