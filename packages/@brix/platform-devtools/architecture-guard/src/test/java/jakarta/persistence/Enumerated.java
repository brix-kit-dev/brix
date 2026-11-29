/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.persistence;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** Stands in for Jakarta Persistence's @Enumerated in the guard's fixtures, under its real name and default: the guard does not depend on it. */
@Retention(RetentionPolicy.RUNTIME)
public @interface Enumerated {

    EnumType value() default EnumType.ORDINAL;
}
