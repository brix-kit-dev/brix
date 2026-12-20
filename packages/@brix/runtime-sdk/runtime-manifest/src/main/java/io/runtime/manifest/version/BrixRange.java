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

import java.util.regex.Pattern;

/**
 * A Brix Range v1, the one way a manifest writes which versions it takes (root BRX-RS-CAP-007 to CAP-010): an exact
 * version, such as {@code 1.4.0}, or a lower and an upper bound with one space between them, such as
 * {@code >=1.2.0 <2.0.0}.
 *
 * <p>Both bounds are always written: a range without an upper bound would take every later major version, which no
 * manifest can know. A prerelease fits only a range that names a prerelease of the same release, so
 * {@code >=1.2.0 <2.0.0} takes neither {@code 1.5.0-rc.1} nor {@code 2.0.0-rc.1}.</p>
 *
 * <p>The JSON Schemas of the manifests have the same pattern, and they, this class and the scaffold are tested with the
 * same vectors, {@code packages/@brix/platform-devtools/schemas/brix-range.v1.vectors.json}.</p>
 */
public final class BrixRange {

    /** The syntax of a range; the JSON Schemas of the manifests have the same pattern. */
    static final String SYNTAX = SemVer.SYNTAX + "|(?:>=|>)" + SemVer.SYNTAX + " (?:<=|<)" + SemVer.SYNTAX;

    private static final Pattern PATTERN = Pattern.compile(SYNTAX);

    private final String text;
    private final Bound lower;
    private final Bound upper;

    private BrixRange(String text, Bound lower, Bound upper) {
        this.text = text;
        this.lower = lower;
        this.upper = upper;
    }

    /**
     * Reads a range.
     *
     * @param text the range as a manifest writes it
     * @return the range
     * @throws IllegalArgumentException when the text is no range, or no version can fit it
     */
    public static BrixRange parse(String text) {
        if (text == null || !PATTERN.matcher(text).matches()) {
            throw new IllegalArgumentException("'" + text + "' is no Brix Range v1: expected an exact version, such as "
                + "1.4.0, or a lower and an upper bound with one space between them, such as >=1.2.0 <2.0.0");
        }
        int space = text.indexOf(' ');
        if (space < 0) {
            Bound exact = new Bound(SemVer.parse(text), true);
            return new BrixRange(text, exact, exact);
        }
        Bound lower = Bound.parse(text.substring(0, space));
        Bound upper = Bound.parse(text.substring(space + 1));
        if (lower.version().compareTo(upper.version()) >= 0) {
            throw new IllegalArgumentException("No version fits '" + text
                + "': its lower bound is not below its upper bound");
        }
        return new BrixRange(text, lower, upper);
    }

    /**
     * Returns the range of one major version's releases: what a provider takes, since a minor or a patch change keeps
     * its contract readable.
     *
     * @param major the major version
     * @return the range, such as {@code >=1.0.0 <2.0.0} for 1
     */
    public static BrixRange releasesOf(int major) {
        Bound lower = new Bound(new SemVer(major, 0, 0, ""), true);
        Bound upper = new Bound(new SemVer(major + 1, 0, 0, ""), false);
        return new BrixRange(">=" + lower.version() + " <" + upper.version(), lower, upper);
    }

    /**
     * Returns whether a version fits this range.
     *
     * @param version the version
     * @return whether it lies between the bounds and, when it is a prerelease, a bound names a prerelease of the same
     *         release
     */
    public boolean contains(SemVer version) {
        int aboveLower = version.compareTo(lower.version());
        int belowUpper = upper.version().compareTo(version);
        return (aboveLower > 0 || aboveLower == 0 && lower.inclusive())
            && (belowUpper > 0 || belowUpper == 0 && upper.inclusive())
            && (!version.isPreRelease()
                || lower.version().isPreReleaseOf(version) || upper.version().isPreReleaseOf(version));
    }

    /**
     * Returns whether the version a message carries fits this range.
     *
     * @param version the version as the message writes it
     * @return {@code false} also for a text that is no version, which fits no range
     */
    public boolean contains(String version) {
        return SemVer.isVersion(version) && contains(SemVer.parse(version));
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof BrixRange that && text.equals(that.text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }

    /** Returns the range as its manifest writes it. */
    @Override
    public String toString() {
        return text;
    }

    private record Bound(SemVer version, boolean inclusive) {

        static Bound parse(String text) {
            boolean inclusive = text.charAt(1) == '=';
            return new Bound(SemVer.parse(text.substring(inclusive ? 2 : 1)), inclusive);
        }
    }
}
