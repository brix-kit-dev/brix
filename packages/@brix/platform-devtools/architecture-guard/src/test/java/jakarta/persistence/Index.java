/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.persistence;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Jakarta Persistence's @Index in the guard's fixtures, under its real name and attributes: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Index {

    String name() default "";

    String columnList();

    String options() default "";
}
