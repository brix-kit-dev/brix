/*
 * Copyright 2026 Brix Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.sdk.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class RequestMetadataMaskingTest {

    @Test
    void anIpv4AddressKeepsItsSlash24() {
        assertEquals("203.0.113.0/24", RequestMetadataMasking.maskAddress("203.0.113.77"));
        assertEquals("203.0.113.0/24", RequestMetadataMasking.maskAddress(" 203.0.113.77 "));
    }

    @Test
    void anIpv6AddressKeepsItsSlash48() {
        assertEquals("2001:db8:85a3::/48", RequestMetadataMasking.maskAddress("2001:db8:85a3:8d3:1319:8a2e:370:7348"));
        assertEquals("2001:db8:0::/48", RequestMetadataMasking.maskAddress("[2001:db8::1]"));
        assertEquals("fe80:0:0::/48", RequestMetadataMasking.maskAddress("fe80::1%eth0"));
    }

    @Test
    void anIpv4MappedAddressIsMaskedAsIpv4() {
        assertEquals("198.51.100.0/24", RequestMetadataMasking.maskAddress("::ffff:198.51.100.9"));
    }

    @Test
    void anythingThatIsNotALiteralAddressIsDropped() {
        assertNull(RequestMetadataMasking.maskAddress(null));
        assertNull(RequestMetadataMasking.maskAddress(""));
        assertNull(RequestMetadataMasking.maskAddress("localhost"));
        assertNull(RequestMetadataMasking.maskAddress("example.com"));
        assertNull(RequestMetadataMasking.maskAddress("999.1.1.1"));
        assertNull(RequestMetadataMasking.maskAddress("01.2.3.4"));
        assertNull(RequestMetadataMasking.maskAddress("203.0.113.77, 10.0.0.1"));
    }

    /** The JDK looks the first five up as names, and reads the others as addresses that nobody would expect. */
    @Test
    void onlyAStrictLiteralAddressGoesToTheJdk() {
        for (String other : List.of("999.1.1.1", "256.0.0.1", ".:1", "localhost", "a.b", "1.2.3", "1", "01.2.3.4", "")) {
            assertFalse(RequestMetadataMasking.isLiteral(other), other);
        }
        for (String literal : List.of("0.0.0.0", "203.0.113.77", "255.255.255.255", "::1", "2001:db8::1",
                "::ffff:198.51.100.9")) {
            assertTrue(RequestMetadataMasking.isLiteral(literal), literal);
        }
    }

    @Test
    void aUserAgentLosesControlCharactersAndIsCut() {
        assertEquals("Mozilla/5.0 test", RequestMetadataMasking.truncateUserAgent("Mozilla/5.0\n test\u0007"));
        assertEquals(RequestMetadataMasking.USER_AGENT_MAX_LENGTH,
            RequestMetadataMasking.truncateUserAgent("x".repeat(1000)).length());
        assertNull(RequestMetadataMasking.truncateUserAgent(" \t "));
        assertNull(RequestMetadataMasking.truncateUserAgent(null));
    }
}
