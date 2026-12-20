/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.runtime.manifest.version;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An exact version as Semantic Versioning 2.0.0 writes it, such as {@code 1.4.0} or {@code 1.4.0-rc.1}.
 *
 * <p>Versions are ordered by their precedence: a prerelease comes before its release, and {@code 1.10.0} after
 * {@code 1.9.0}. Build metadata, as in {@code 1.4.0+build.7}, may be written and says nothing about precedence, so it
 * is not kept: {@code 1.4.0+build.7} and {@code 1.4.0} are the same version here.</p>
 */
public final class SemVer implements Comparable<SemVer> {

    /** At most nine digits, so that every number a version may carry fits an {@code int}. */
    private static final String NUMBER = "(?:0|[1-9][0-9]{0,8})";

    private static final String IDENTIFIER = "(?:0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)";

    /** The syntax of a version; the JSON Schemas of the manifests have the same pattern. */
    static final String SYNTAX = NUMBER + "\\." + NUMBER + "\\." + NUMBER
        + "(?:-" + IDENTIFIER + "(?:\\." + IDENTIFIER + ")*)?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?";

    private static final Pattern PATTERN = Pattern.compile(SYNTAX);

    /**
     * The longest text read as a version. A message carries the text its sender wrote, and matching thousands of labels
     * would overflow the stack.
     */
    private static final int MAX_LENGTH = 256;

    private final int major;
    private final int minor;
    private final int patch;
    private final String preRelease;

    SemVer(int major, int minor, int patch, String preRelease) {
        this.major = major;
        this.minor = minor;
        this.patch = patch;
        this.preRelease = preRelease;
    }

    /**
     * Reads an exact version.
     *
     * @param text the version
     * @return the version, without its build metadata
     * @throws IllegalArgumentException when the text is no version
     */
    public static SemVer parse(String text) {
        if (!isVersion(text)) {
            throw new IllegalArgumentException("'" + text
                + "' is no version: expected <major>.<minor>.<patch>, such as 1.4.0 or 1.4.0-rc.1");
        }
        int build = text.indexOf('+');
        String version = build < 0 ? text : text.substring(0, build);
        int hyphen = version.indexOf('-');
        String[] numbers = (hyphen < 0 ? version : version.substring(0, hyphen)).split("\\.");
        return new SemVer(Integer.parseInt(numbers[0]), Integer.parseInt(numbers[1]), Integer.parseInt(numbers[2]),
            hyphen < 0 ? "" : version.substring(hyphen + 1));
    }

    /**
     * Returns whether a text is an exact version.
     *
     * @param text the text, or {@code null}
     * @return whether {@link #parse} reads it
     */
    public static boolean isVersion(String text) {
        return text != null && text.length() <= MAX_LENGTH && PATTERN.matcher(text).matches();
    }

    /**
     * Returns the major version, which changes when a contract stops being compatible.
     *
     * @return the major version
     */
    public int major() {
        return major;
    }

    /** Whether this is a prerelease of the release another version belongs to. */
    boolean isPreReleaseOf(SemVer other) {
        return isPreRelease() && major == other.major && minor == other.minor && patch == other.patch;
    }

    boolean isPreRelease() {
        return !preRelease.isEmpty();
    }

    /** Orders versions by the precedence of Semantic Versioning 2.0.0, §11. */
    @Override
    public int compareTo(SemVer other) {
        int result = Integer.compare(major, other.major);
        if (result == 0) {
            result = Integer.compare(minor, other.minor);
        }
        if (result == 0) {
            result = Integer.compare(patch, other.patch);
        }
        return result == 0 ? comparePreReleases(preRelease, other.preRelease) : result;
    }

    private static int comparePreReleases(String left, String right) {
        if (left.isEmpty() || right.isEmpty()) {
            // The release comes after all its prereleases.
            return Boolean.compare(left.isEmpty(), right.isEmpty());
        }
        String[] lefts = left.split("\\.");
        String[] rights = right.split("\\.");
        for (int i = 0; i < Math.min(lefts.length, rights.length); i++) {
            int result = compareIdentifiers(lefts[i], rights[i]);
            if (result != 0) {
                return result;
            }
        }
        return Integer.compare(lefts.length, rights.length);
    }

    private static int compareIdentifiers(String left, String right) {
        boolean number = isNumber(left);
        if (number != isNumber(right)) {
            return number ? -1 : 1;
        }
        // A number has no leading zero, so the longer of two is the greater.
        return number && left.length() != right.length()
            ? Integer.compare(left.length(), right.length())
            : left.compareTo(right);
    }

    private static boolean isNumber(String identifier) {
        return identifier.chars().allMatch(character -> character >= '0' && character <= '9');
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SemVer that && compareTo(that) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(major, minor, patch, preRelease);
    }

    @Override
    public String toString() {
        return major + "." + minor + "." + patch + (isPreRelease() ? "-" + preRelease : "");
    }
}
