/*
 * Copyright 2026 Brix Authors. Licensed under Apache-2.0.
 */
package io.brix.samples.fixturereflection.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * A plugin class that uses {@code Class} only as a type token, with what javac compiles to invokedynamic or to a
 * {@code SerializedLambda}: a serializable lambda, records of a sealed interface, a pattern, an enum switch,
 * {@code assert}, method references on a class literal, an array constructor reference, an anonymous generic subclass:
 * allowed.
 */
public final class UsesTypeTokens {

    /** A serializable lambda's type, as Spring Data's {@code Specification}: javac writes its deserializer. */
    public interface Specification extends Serializable {

        boolean test(String value);
    }

    /** A sealed interface with two records. */
    public sealed interface Shape permits Circle, Square {
    }

    /** A circle. */
    public record Circle(double radius) implements Shape {
    }

    /** A square. */
    public record Square(double side) implements Shape {
    }

    /** An enum, switched on below. */
    public enum Color { RED, GREEN }

    /** A generic type token, subclassed anonymously below. */
    public abstract static class TypeToken<T> {
    }

    public String describe(Object other) throws IOException {
        assert other != null;
        Specification specification = value -> value.isEmpty();
        Predicate<Object> isString = String.class::isInstance;
        List<String> names = Stream.of("a", "b").filter(specification::test).map(String.class::cast).toList();
        String[] array = names.stream().toArray(String[]::new);
        TypeToken<List<String>> token = new TypeToken<>() { };
        Shape shape = other instanceof String ? new Circle(1) : new Square(2);
        String kind = shape instanceof Circle circle ? "circle " + circle.radius() : "square";
        String colorName;
        switch (Color.valueOf("RED")) {
            case RED -> colorName = "r";
            default -> colorName = "g";
        }
        boolean kinds = Number.class.isAssignableFrom(Integer.class) && int[].class.isArray()
            && !String.class.isInterface() && Color.class.isEnum() && Circle.class.isRecord();
        try (InputStream in = UsesTypeTokens.class.getResourceAsStream("/fixture-reflection.txt")) {
            return getClass().getSimpleName() + UsesTypeTokens.class.getName() + kinds + int[].class.getComponentType()
                + Color.class.getEnumConstants().length + isString.test(other) + array.length + token + kind + colorName
                + (in == null);
        }
    }

    /** The other members of {@code Class} the rule lets through, so that the fixture uses each of them. */
    public String tokens() {
        Class<?> type = String.class;
        return type.getCanonicalName() + type.getTypeName() + type.getPackageName() + type.toString()
            + type.describeConstable() + type.descriptorString() + type.isPrimitive() + type.isAnnotation()
            + type.isSealed() + type.isHidden() + type.isSynthetic() + type.isAnonymousClass() + type.isLocalClass()
            + type.isMemberClass() + type.componentType() + type.arrayType()
            + type.getResource("/fixture-reflection.txt");
    }
}
