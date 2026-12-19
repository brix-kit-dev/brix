/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.admin.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.brix.platform.admin.dto.PlatformSetupTotpInitRequest;
import io.brix.platform.identity.internal.PlatformIdentityAdministration;
import io.brix.platform.identity.internal.SetupLinkRefusedException;
import io.brix.platform.identity.internal.SetupTotpChallengeView;
import io.runtime.orchestrator.operational.OperationalContext;
import io.runtime.sdk.plugin.EndpointInvocation;

class InitPlatformSetupTotpHandlerTest {

    private static final Map<String, String> LINK = Map.of("token", "setup-token");

    private final PlatformIdentityAdministration owner = mock(PlatformIdentityAdministration.class);
    private InitPlatformSetupTotpHandler handler;

    @BeforeEach
    void handler() {
        OperationalContext context = mock(OperationalContext.class);
        when(context.requireInternalContract(PlatformIdentityAdministration.class)).thenReturn(owner);
        handler = new InitPlatformSetupTotpHandler(context);
    }

    @Test
    void theOwnersChallengeIsTheAnswer() {
        when(owner.initTotp("setup-token")).thenReturn(new SetupTotpChallengeView("challenge", "otpauth://totp/Brix"));

        var response = handler.handle(invocation(LINK));

        assertEquals("challenge", response.challengeId());
        assertEquals("otpauth://totp/Brix", response.otpauthUri());
    }

    /** Whoever comes after the request that finished the setup is told so, 400 and not 500 (D289). */
    @Test
    void aLinkTheOwnerRefusesIsAnExpectedFailure() {
        SetupLinkRefusedException refused = new SetupLinkRefusedException("setup token is invalid");
        when(owner.initTotp("setup-token")).thenThrow(refused);

        PlatformAdminEndpointException failure =
            assertThrows(PlatformAdminEndpointException.class, () -> handler.handle(invocation(LINK)));

        assertSame(PlatformAdminEndpointException.Code.SETUP_LINK_INVALID, failure.code());
        assertSame(refused, failure.getCause());
    }

    /** The runtime checks no request of an untyped handler: one without a link is refused as one with a wrong link. */
    @Test
    void aRequestThatNamesNoLinkIsRefusedAlike() {
        when(owner.initTotp(null)).thenThrow(new SetupLinkRefusedException("setup token is required"));

        for (Object body : new Object[] {null, List.of("setup-token"), "setup-token", Map.of()}) {
            assertSame(PlatformAdminEndpointException.Code.SETUP_LINK_INVALID,
                assertThrows(PlatformAdminEndpointException.class, () -> handler.handle(invocation(body))).code());
        }
    }

    /** A host that cannot enroll an authenticator app is a fault, which the runtime answers 500 and logs. */
    @Test
    void anythingElseIsAFault() {
        for (RuntimeException fault : List.of(new IllegalStateException("TotpCapability is required"),
                new IllegalArgumentException("the host's encryption has no such key"))) {
            doThrow(fault).when(owner).initTotp("setup-token");

            assertSame(fault, assertThrows(RuntimeException.class, () -> handler.handle(invocation(LINK))));
        }
    }

    /** The runtime hands the body on as it read it: no typed request, but what the JSON held. */
    @SuppressWarnings("unchecked")
    private static EndpointInvocation<PlatformSetupTotpInitRequest> invocation(Object body) {
        return (EndpointInvocation<PlatformSetupTotpInitRequest>) (EndpointInvocation<?>) new EndpointInvocation<>(body,
            Map.of(), Map.of(), Map.of(), Optional.empty(), Optional.empty(), Optional.of("trace-1"),
            Instant.now().plusSeconds(30));
    }
}
