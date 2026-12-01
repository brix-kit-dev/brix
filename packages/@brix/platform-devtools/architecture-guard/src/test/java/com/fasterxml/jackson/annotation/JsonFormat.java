/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package com.fasterxml.jackson.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Stand-in for Jackson's format annotation, under its real name: its {@code shape} member defaults to a constant of a
 * nested enum, so a class that writes {@code @JsonFormat} without a shape depends on that enum only through the default.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER, ElementType.TYPE})
public @interface JsonFormat {

    /**
     * The shape of the value.
     *
     * @return the shape
     */
    Shape shape() default Shape.ANY;

    /**
     * The pattern.
     *
     * @return the pattern
     */
    String pattern() default "";

    /** The shapes of a value. */
    enum Shape {
        /** Whatever the type gives. */
        ANY,
        /** A string. */
        STRING
    }
}
