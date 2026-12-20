/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.external;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The host's directory and the targets it refuses (root BRX-RS-ERROR-014; standard-link plan L8.3).
 */
class ExternalServiceDirectoryTest {

    @Test
    void anAddressIsAnAbsoluteUrlWhosePathPrefixesEveryRequest() {
        ExternalServiceDirectory directory = ExternalServiceDirectory.of(
            Map.of("keys", "https://www.googleapis.com/", "billing", "https://billing.example.test:8443/api/v2/"),
            true);

        assertEquals(Optional.of(URI.create("https://www.googleapis.com")), directory.address("keys"));
        assertEquals(Optional.of(URI.create("https://billing.example.test:8443/api/v2")), directory.address("billing"));
        assertTrue(directory.address("other").isEmpty());
    }

    @Test
    void aProductionHostTakesHttpsOnlyAndNoAddressNamesAUserQueryOrFragment() {
        assertThrows(IllegalArgumentException.class,
            () -> ExternalServiceDirectory.of(Map.of("keys", "http://keys.example.test"), true));
        assertEquals(Optional.of(URI.create("http://keys.example.test")),
            ExternalServiceDirectory.of(Map.of("keys", "http://keys.example.test"), false).address("keys"));
        for (String url : List.of("ftp://keys.example.test", "https://user:secret@keys.example.test",
                "https://keys.example.test/?a=1", "https://keys.example.test/#x", "keys.example.test", "https://")) {
            assertThrows(IllegalArgumentException.class,
                () -> ExternalServiceDirectory.of(Map.of("keys", url), false), url);
        }
    }

    @Test
    void aServiceNamesEachOfItsPoliciesAndNoneStandsInForOneItLeavesOut() {
        // Root BRX-RS-MANIFEST-018; standard-link plan D300.
        List<String> policies = List.of("none", "external-default", "external-no-retry", "external-standard");
        assertEquals("none", service(policies).authPolicyRef());
        for (int place = 0; place < policies.size(); place++) {
            for (String unknown : List.of("", "any")) {
                List<String> named = new ArrayList<>(policies);
                named.set(place, unknown);
                IllegalArgumentException refused =
                    assertThrows(IllegalArgumentException.class, () -> service(named), named.toString());
                assertTrue(refused.getMessage().contains("policy '" + unknown + "'; the runtime knows"),
                    refused.getMessage());
            }
        }
    }

    private static ExternalServiceDeclaration service(List<String> policies) {
        return new ExternalServiceDeclaration("keys", "keys", policies.get(0), policies.get(1), policies.get(2),
            policies.get(3));
    }

    @Test
    void aNameTheHostListsAsItsOwnIsRefused() throws Exception {
        InetAddress publicAddress = InetAddress.getByAddress(new byte[] {(byte) 198, 51, 100, 7});
        ExternalTargetPolicy policy = new ExternalTargetPolicy(List.of("host.example.test"), Set::of, name -> {
            if ("host.example.test".equals(name) || "alias.example.test".equals(name)) {
                return new InetAddress[] {publicAddress};
            }
            if ("elsewhere.example.test".equals(name)) {
                return new InetAddress[] {InetAddress.getByAddress(new byte[] {(byte) 203, 0, 113, 10})};
            }
            throw new UnknownHostException(name);
        });

        assertEquals(Optional.of("this-host"), policy.refusal("alias.example.test"));
        assertEquals(Optional.empty(), policy.refusal("elsewhere.example.test"));
        assertThrows(UnknownHostException.class, () -> policy.refusal("missing.example.test"));
    }
}
