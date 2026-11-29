/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.persistence;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Jakarta Persistence's @OneToMany in the guard's fixtures, under its real name and defaults: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface OneToMany {

    CascadeType[] cascade() default {};

    FetchType fetch() default FetchType.LAZY;

    String mappedBy() default "";
}
