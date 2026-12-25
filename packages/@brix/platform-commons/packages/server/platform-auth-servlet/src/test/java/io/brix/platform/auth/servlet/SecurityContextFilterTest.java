/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.auth.servlet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import io.brix.platform.auth.context.AuthenticatedUser;
import io.brix.platform.auth.context.SecurityContextHolder;
import io.brix.platform.auth.jwt.JwtProperties;
import io.brix.platform.auth.jwt.JwtValidator;
import io.brix.platform.auth.jwt.JwtValidator.JwtValidationException;
import io.runtime.sdk.capability.PersistenceCapabilityException;
import io.runtime.sdk.capability.PersistenceCapabilityException.Code;

/**
 * What a call gets whose token is good, bad, or cannot be checked now (review of 2026-12-25, finding 10; waits and
 * connections design §3.6).
 */
class SecurityContextFilterTest {

    private final JwtValidator validator = mock(JwtValidator.class);
    private final SecurityContextHolder user = new SecurityContextHolder();
    private final SecurityContextFilter filter = new SecurityContextFilter(validator, user, new JwtProperties());
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain dispatcher = new MockFilterChain();

    SecurityContextFilterTest() {
        request.addHeader("Authorization", "Bearer token");
    }

    /** It was 500, or 401 when a connection broke in the check: whoever was signed in was told that they were not. */
    @ParameterizedTest
    @EnumSource(value = Code.class, names = {"UNAVAILABLE", "TIMEOUT", "LOCK_TIMEOUT"})
    void aTokenThatCannotBeCheckedNowIsAnswered503(Code why) throws Exception {
        when(validator.validate("token")).thenThrow(failure(why));

        filter.doFilter(request, response, dispatcher);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentType()).isEqualTo("application/json");
        assertThat(response.getContentAsString()).matches("\\{\"errorCode\":\"endpoint.authentication_unavailable\","
                + "\"message\":\"endpoint.authentication_unavailable\",\"traceId\":\"[0-9a-f]{32}\"}");
        assertThat(dispatcher.getRequest()).as("no entry sees the call as a stranger's").isNull();
    }

    @Test
    void aDefectOfTheCheckIsNotSaidToPass() throws Exception {
        when(validator.validate("token")).thenThrow(failure(Code.FAILURE));

        assertThatThrownBy(() -> filter.doFilter(request, response, dispatcher))
                .isInstanceOf(PersistenceCapabilityException.class);
        assertThat(dispatcher.getRequest()).isNull();
    }

    @Test
    void aTokenThatIsNotValidLeavesTheDecisionToTheDispatcher() throws Exception {
        when(validator.validate("token"))
                .thenThrow(new JwtValidationException("Token has expired", JwtValidationException.Reason.EXPIRED));

        filter.doFilter(request, response, dispatcher);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(dispatcher.getRequest()).isNotNull();
    }

    @Test
    void theUserIsThereForTheCallAndGoneAfterIt() throws Exception {
        AuthenticatedUser alice = new AuthenticatedUser();
        when(validator.validate("token")).thenReturn(alice);

        filter.doFilter(request, response, (call, answer) -> assertThat(user.getCurrentUser()).containsSame(alice));

        assertThat(user.getCurrentUser()).isEmpty();
    }

    private static PersistenceCapabilityException failure(Code code) {
        return new PersistenceCapabilityException(code, Map.of("owner", "platform-identity"));
    }
}
