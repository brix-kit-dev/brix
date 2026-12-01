/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package jakarta.validation.constraints;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Stand-in for Bean Validation's constraint, under its real name, with its retention and targets. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER, ElementType.TYPE_USE})
public @interface NotBlank {

    /**
     * The message key.
     *
     * @return the message
     */
    String message() default "{jakarta.validation.constraints.NotBlank.message}";

    /**
     * The validation groups.
     *
     * @return the groups
     */
    Class<?>[] groups() default {};
}
