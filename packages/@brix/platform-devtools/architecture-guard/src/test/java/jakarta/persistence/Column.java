/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.persistence;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Jakarta Persistence's @Column in the guard's fixtures, under its real name and attributes: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Column {

    String name() default "";

    String columnDefinition() default "";

    String options() default "";

    int length() default 255;

    String comment() default "";
}
