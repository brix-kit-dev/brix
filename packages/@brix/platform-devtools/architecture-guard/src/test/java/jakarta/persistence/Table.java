/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.persistence;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Jakarta Persistence's @Table in the guard's fixtures, under its real name and attributes: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Table {

    String name() default "";

    String schema() default "";

    String catalog() default "";

    Index[] indexes() default {};

    CheckConstraint[] check() default {};

    String comment() default "";

    String options() default "";
}
