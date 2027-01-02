/*
 * Copyright 2026 Brix Platform Authors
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
package io.brix.platform.identity.service;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.regex.Pattern;

import io.brix.platform.identity.bootstrap.SuperAdminBootstrapProperties;
import io.brix.platform.identity.security.SecretHashing;

/**
 * The setup code that this host was started with (super-admin {@code BRX-SA-BOOT-003}). Whoever has it decides who
 * the first administrator is. So a host with one that is easy to guess does not start, and after a short time the code
 * opens nothing until the host starts again.
 */
final class BootstrapSetupCode {

    /** 24 random bytes in Base64, or 16 in hexadecimal digits. */
    private static final int MIN_LENGTH = 32;
    private static final int MIN_DIFFERENT = 8;
    /** What somebody writes who means to put a random one there later. */
    private static final Pattern PLACEHOLDER =
        Pattern.compile("change|replace|password|secret|example|setup.?code", Pattern.CASE_INSENSITIVE);

    private final boolean enabled;
    private final String hash;
    private final OffsetDateTime expiresAt;

    BootstrapSetupCode(SuperAdminBootstrapProperties properties, Clock clock) {
        String code = properties.getSetupCode() == null ? "" : properties.getSetupCode().trim();
        this.enabled = properties.isEnabled();
        if (enabled && !code.isEmpty() && isEasyToGuess(code)) {
            throw new IllegalStateException("brix.platform.bootstrap.super-admin.setup-code is easy to guess, and"
                + " whoever guesses it decides who administers this installation. Take a random one of at least "
                + MIN_LENGTH + " characters (openssl rand -base64 24). If the installation has its administrator"
                + " already, set brix.platform.bootstrap.super-admin.enabled to false.");
        }
        this.hash = code.isEmpty() ? null : SecretHashing.sha256Base64Url(code);
        this.expiresAt = OffsetDateTime.now(clock).plusSeconds(Math.max(60L, properties.getSetupCodeTtlSeconds()));
    }

    /**
     * Short, or of a few characters, or the same piece over and over, or words. Of the random ones of 32 hexadecimal
     * digits this refuses one in three million, because it has no letter.
     */
    private static boolean isEasyToGuess(String code) {
        long kinds = (code.chars().anyMatch(Character::isDigit) ? 1 : 0)
            + (code.chars().anyMatch(Character::isLowerCase) ? 1 : 0)
            + (code.chars().anyMatch(Character::isUpperCase) ? 1 : 0);
        boolean repeated = (code + code).indexOf(code, 1) < code.length();
        return code.length() < MIN_LENGTH || code.chars().distinct().count() < MIN_DIFFERENT || kinds < 2 || repeated
            || PLACEHOLDER.matcher(code).find();
    }

    /** Whether the installation lets a first administrator be created at all. */
    boolean isEnabled() {
        return enabled;
    }

    /** Whether the installation has a setup code. */
    boolean isConfigured() {
        return hash != null;
    }

    /** What is kept of the code, or null without one. */
    String hash() {
        return hash;
    }

    /** When the code stops opening sessions. */
    OffsetDateTime expiresAt() {
        return expiresAt;
    }

    /** Whether this is the code. */
    boolean matches(String presented) {
        // A missing code is refused as a wrong one, before it is hashed: hashing refuses a blank secret.
        return hash != null && presented != null && !presented.isBlank() && SecretHashing.matches(presented, hash);
    }
}
