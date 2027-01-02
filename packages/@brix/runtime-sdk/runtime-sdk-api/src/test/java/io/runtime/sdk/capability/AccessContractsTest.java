/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */
package io.runtime.sdk.capability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import io.runtime.sdk.capability.IdentityAccountCapability.OperatorSetupRequest;
import io.runtime.sdk.capability.JwtIssuerCapability.ActorTokenRequest;
import io.runtime.sdk.capability.JwtIssuerCapability.AuthenticationContext;
import io.runtime.sdk.capability.JwtIssuerCapability.BootstrapSetupTokenRequest;
import io.runtime.sdk.capability.JwtIssuerCapability.IdentityTokenRequest;
import io.runtime.sdk.capability.JwtIssuerCapability.PlatformAccessTokenRequest;
import io.runtime.sdk.capability.TenantAccessCapability.DiscoveryContext;
import io.runtime.sdk.capability.TenantAccessCapability.DiscoveryContext.Purpose;
import io.runtime.sdk.capability.TenantAccessCapability.InvitationKind;
import io.runtime.sdk.capability.TenantAccessCapability.PendingInvitationRecord;

/**
 * What the identity protocol surface may ask the tenant module, the identity module and the token issuer
 * (multi-tenant §6.3, §6.4, §8; convergence list points 45v-9 and 45v-10). One more lookup is a decision: each names
 * its tenant, or is registered across tenants. So is one more way to issue a token.
 */
class AccessContractsTest {

    @Test
    void everyTenantLookupNamesItsTenantOrIsRegisteredAcrossTenants() {
        assertEquals(List.of("findMembership(Long, Long)", "findMembershipByContext(Long, String)",
            "findPendingFirstOwnerInvitation(String)", "findPendingInvitation(String)",
            "findPrincipalshipByContext(Long, String)", "getActiveMemberships(Long, DiscoveryContext)",
            "recordReverification(Long, Long)"),
            signatures(TenantAccessCapability.class));
    }

    /** Root BRX-RS-CAP-019: a tenant module that knows of first owners only still has its invitations found. */
    @Test
    @SuppressWarnings("removal")
    void aTenantModuleWithoutInvitationsOfMembersStillHasThoseOfFirstOwnersFound() {
        InvocationHandler older = (self, method, arguments) -> switch (method.getName()) {
            case "findPendingFirstOwnerInvitation" -> "a link".equals(arguments[0])
                ? Optional.of(new TenantAccessCapability.FirstOwnerInvitationRecord(7L, "Acme", "owner@example.test",
                    Instant.EPOCH))
                : Optional.empty();
            case "findPendingInvitation" -> InvocationHandler.invokeDefault(self, method, arguments);
            default -> throw new IllegalStateException(method.getName());
        };
        TenantAccessCapability tenants = (TenantAccessCapability) Proxy.newProxyInstance(
            getClass().getClassLoader(), new Class<?>[] {TenantAccessCapability.class}, older);

        assertEquals(Optional.of(new PendingInvitationRecord(7L, "Acme", "owner@example.test",
            InvitationKind.FIRST_OWNER)), tenants.findPendingInvitation("a link"));
        assertEquals(Optional.empty(), tenants.findPendingInvitation("another link"));
    }

    /** Each discovery is in the platform audit with why and through which entry it was made (multi-tenant §6.3). */
    @Test
    void aDiscoverySaysWhyAndThroughWhichEntry() {
        assertThrows(NullPointerException.class, () -> new DiscoveryContext("203.0.113.9", null, "bff"));
        assertThrows(NullPointerException.class, () -> new DiscoveryContext("203.0.113.9", Purpose.LOGIN, null));
        for (String odd : List.of("", " ", "BFF", "hosted login", "bff\n", "b".repeat(33))) {
            assertThrows(IllegalArgumentException.class,
                () -> new DiscoveryContext("203.0.113.9", Purpose.LOGIN, odd), odd);
        }
        assertEquals("bff", new DiscoveryContext(null, Purpose.SWITCH, "bff").client(), "the address can be missing");
    }

    @Test
    void theIdentityModuleTakesNoPasswordOutsideACredentialSetup() {
        assertEquals(List.of("addPlatformPasskey(String, NewPlatformPasskey, String)", "beginTotpEnrollment(String)",
            "completeCredentialSetup(String, String, String)",
            "completePlatformPasskeyLogin(PlatformPasskeyUse)", "completePlatformSetup(PlatformSetupCompletion)",
            "findActivePlatformAdmin(Long)",
            "findCredentialSetup(String)", "findIdentityByEmail(String)", "findIdentityById(Long)",
            "findPlatformAccount(String)", "findPlatformPasskey(String)",
            "getTokenVersion(Long)", "isTotpEnabled(Long)", "newPlatformRecoveryCodes()",
            "openPlatformSetup(String, String, String)", "platformLoginStands(Long, Instant)",
            "recordPlatformLoginRefusal(String, PlatformLoginRefusal, String)",
            "recordPlatformSessionEnd(Long, PlatformSessionEnd, String)",
            "rejectNewPassword(Long, String)", "removePlatformPasskey(String, String, String)",
            "replacePlatformRecoveryCodes(String, List, String)", "sendPlatformSetupLink(OperatorSetupRequest)",
            "sendPlatformSetupLink(String, String, String)",
            "verifyTotp(Long, String)"),
            signatures(IdentityAccountCapability.class));
    }

    @Test
    void everyKindOfTokenIsIssuedInOneWay() {
        assertEquals(List.of("issueActorAccessToken(ActorTokenRequest, AuthenticationContext)",
            "issueBootstrapSetupToken(BootstrapSetupTokenRequest)", "issueIdentityToken(IdentityTokenRequest)",
            "issueOidcIdToken(OidcIdTokenRequest)",
            "issuePlatformAccessToken(PlatformAccessTokenRequest, AuthenticationContext)",
            "publicJwkSet()"),
            signatures(JwtIssuerCapability.class));
        assertEquals(List.of("issuePlatformAccessToken"), Arrays.stream(JwtIssuerCapability.class.getMethods())
            .filter(Method::isDefault).map(Method::getName).toList(),
            "an issuer provides every one of them, but those that came later (root BRX-RS-CAP-019)");
    }

    /** The platform audit has who asked, why, and how they made sure, and never a mail address or a link. */
    @Test
    void anOperatorSaysWhyAndHowTheyMadeSureOfThePerson() {
        OperatorSetupRequest asked = new OperatorSetupRequest(" admin@example.invalid ", "alice", " lost the phone ",
            "met in person");
        assertEquals(List.of("admin@example.invalid", "alice", "lost the phone", "met in person"),
            List.of(asked.email(), asked.operator(), asked.reason(), asked.confirmation()));

        for (String odd : Arrays.asList(null, "", " ", "x".repeat(201), "two\nlines", "two\u2028lines",
                "un\u200Bseen", "turned\u202Eround")) {
            assertThrows(IllegalArgumentException.class,
                () -> new OperatorSetupRequest("admin@example.invalid", odd, "lost the phone", "met in person"), odd);
        }
        for (String odd : Arrays.asList(null, "", " ", "x".repeat(201), "two\nlines", "two\u2029lines", "un\u200Bseen",
                "turned\u202Eround", "mail to bob@example.invalid", "see https://example.invalid/4711")) {
            assertThrows(IllegalArgumentException.class,
                () -> new OperatorSetupRequest("admin@example.invalid", "alice", odd, "met in person"), odd);
            assertThrows(IllegalArgumentException.class,
                () -> new OperatorSetupRequest("admin@example.invalid", "alice", "lost the phone", odd), odd);
        }
        assertEquals("alice@example.invalid", new OperatorSetupRequest("admin@example.invalid",
            "alice@example.invalid", "lost the phone", "met in person").operator(), "a host may name them so");
        for (String odd : Arrays.asList(null, "", " ", "x".repeat(300) + "@example.invalid")) {
            assertThrows(IllegalArgumentException.class,
                () -> new OperatorSetupRequest(odd, "alice", "lost the phone", "met in person"), odd);
        }
    }

    /** An issuer from before 3.4.0 refuses a platform login: it does not sign something else in its place. */
    @Test
    void anIssuerThatDoesNotKnowThePlatformLoginSignsNothingForIt() {
        JwtIssuerCapability older = (JwtIssuerCapability) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[] {JwtIssuerCapability.class},
            (proxy, method, arguments) -> InvocationHandler.invokeDefault(proxy, method, arguments));
        assertThrows(UnsupportedOperationException.class, () -> older.issuePlatformAccessToken(
            new PlatformAccessTokenRequest(7L, null, null, "PLATFORM_SUPER_ADMIN", 1L),
            new AuthenticationContext(AuthenticationContext.PHISHING_RESISTANT, List.of("hwk", "user"), Instant.EPOCH,
                "sid")));
    }

    /** Root S-19: what makes a login phishing-resistant stands in {@code amr}, or the login does not call itself so. */
    @Test
    void aPhishingResistantLoginNamesTheKeyItWasMadeWith() {
        for (List<String> methods : List.of(List.of("hwk", "user"), List.of("swk", "user"), List.of("pwd", "hwk"))) {
            assertEquals(methods, new AuthenticationContext(AuthenticationContext.PHISHING_RESISTANT, methods,
                Instant.EPOCH, "sid").amr());
        }
        for (List<String> methods : List.of(List.of("pwd", "otp"), List.of("user"), List.of("sms", "pwd"))) {
            assertThrows(IllegalArgumentException.class, () -> new AuthenticationContext(
                AuthenticationContext.PHISHING_RESISTANT, methods, Instant.EPOCH, "sid"), methods.toString());
            assertEquals(methods, new AuthenticationContext("brix:aal2", methods, Instant.EPOCH, "sid").amr());
        }
    }

    /** The host checks a token by its identity, its tenant and its context: no request leaves one of them out. */
    @Test
    void aTokenRequestNamesWhatItsTokenIsCheckedBy() throws ReflectiveOperationException {
        Map<Class<? extends Record>, List<String>> required = Map.of(
            ActorTokenRequest.class,
            List.of("identityId", "tenantId", "memberId", "memberType", "roles", "contextId"),
            IdentityTokenRequest.class, List.of("identityId"),
            PlatformAccessTokenRequest.class, List.of("identityId", "platformRole"),
            BootstrapSetupTokenRequest.class, List.of("bootstrapAdminId", "identityId", "permissions", "jti"));

        List<String> incomplete = new ArrayList<>();
        for (var entry : required.entrySet()) {
            Class<? extends Record> request = entry.getKey();
            assertEquals(1, request.getDeclaredConstructors().length, "one way to make " + request.getSimpleName());
            assertTrue(canBeMade(request, "nothing", null), request.getSimpleName() + " with everything");
            for (String name : entry.getValue()) {
                if (canBeMade(request, name, null) || canBeMade(request, name, " ")) {
                    incomplete.add(request.getSimpleName() + " without " + name);
                }
            }
        }
        assertEquals(List.of(), incomplete, "requests that can be made without what their token is checked by");
    }

    /** Whether a request can be made of a value for each of its components, and of {@code instead} for one of them. */
    private static boolean canBeMade(Class<? extends Record> request, String without, Object instead)
            throws ReflectiveOperationException {
        Map<Class<?>, Object> samples = Map.of(Long.class, 7L, long.class, 1L, String.class, "x",
            List.class, List.of("x"));
        RecordComponent[] components = request.getRecordComponents();
        Object[] values = Arrays.stream(components)
            .map(component -> component.getName().equals(without) ? instead : samples.get(component.getType()))
            .toArray();
        try {
            request.getDeclaredConstructor(Arrays.stream(components).map(RecordComponent::getType)
                .toArray(Class<?>[]::new)).newInstance(values);
            return true;
        } catch (InvocationTargetException | IllegalArgumentException refused) {
            return false; // by the request itself, or because a text is no number and no list
        }
    }

    private static List<String> signatures(Class<?> contract) {
        return Arrays.stream(contract.getDeclaredMethods()).filter(method -> Modifier.isPublic(method.getModifiers()))
            .map(AccessContractsTest::signature).sorted().toList();
    }

    private static String signature(Method method) {
        return method.getName() + Arrays.stream(method.getParameterTypes()).map(Class::getSimpleName)
            .collect(Collectors.joining(", ", "(", ")"));
    }
}
