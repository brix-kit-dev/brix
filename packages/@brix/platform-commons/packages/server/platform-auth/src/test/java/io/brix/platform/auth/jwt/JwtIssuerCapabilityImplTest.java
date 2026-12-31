package io.brix.platform.auth.jwt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import io.brix.platform.auth.PlatformPermissions;
import io.brix.platform.auth.context.AuthenticatedUser;
import io.brix.platform.auth.enums.TokenRole;
import io.brix.platform.auth.enums.TokenType;
import io.brix.platform.auth.jwt.JwtValidator.JwtValidationException.Reason;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.JwtIssuerCapability.ActorTokenRequest;
import io.runtime.sdk.capability.JwtIssuerCapability.AuthenticationContext;
import io.runtime.sdk.capability.JwtIssuerCapability.IdentityTokenRequest;
import io.runtime.sdk.capability.JwtIssuerCapability.IssuedToken;
import io.runtime.sdk.capability.JwtIssuerCapability.OidcIdTokenRequest;
import io.runtime.sdk.capability.JwtIssuerCapability.PlatformAccessTokenRequest;
import io.runtime.sdk.capability.TenantAccessCapability;

class JwtIssuerCapabilityImplTest {

    private static final String RS256 = "{\"alg\":\"RS256\",\"typ\":\"JWT\"}";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void tokensNameTheirTenantInTidOnly(@TempDir Path tempDir) throws Exception {
        // Convergence list point 45m-3 (review item A5 c): the contract names a token's tenant tid (multi-tenant §8).
        // The issuer wrote tenant_id next to it, and the host read only tenant_id.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        JwtValidator validator = host(properties);
        Map<String, String> tokens = Map.of(
                "actor", actorToken(issuer),
                "subject", subjectToken(keys, properties));

        for (Map.Entry<String, String> token : tokens.entrySet()) {
            Map<String, Object> claims = decodePayload(token.getValue());
            assertEquals("42", claims.get("tid"), token.getKey());
            assertFalse(claims.containsKey("tenant_id"), token.getKey());
            assertEquals("42", validator.validate(token.getValue()).getTenantId(), token.getKey());
            // tid alone names the tenant: next to a tenant_id that names another, and only as a text.
            claims.put("tenant_id", "43");
            assertEquals("42", validator.validate(signed(keys, claims)).getTenantId(), token.getKey() + " and 43");
            claims.put("tid", 42);
            assertInvalid(validator, signed(keys, claims), token.getKey() + " whose tid is a number");
            claims.put("tid", List.of("42"));
            assertInvalid(validator, signed(keys, claims), token.getKey() + " whose tid is a list");
            // An actor's or a subject's token that names no tenant in tid is refused, whatever tenant_id says.
            claims.put("tid", " ");
            assertThrows(JwtValidator.JwtValidationException.class,
                    () -> validator.validate(signed(keys, claims)), token.getKey() + " with a blank tid");
            claims.remove("tid");
            assertThrows(JwtValidator.JwtValidationException.class,
                    () -> validator.validate(signed(keys, claims)), token.getKey() + " with tenant_id only");
        }
    }

    @Test
    void actorTokensCarryNoPermissionList(@TempDir Path tempDir) throws Exception {
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);

        Map<String, Object> actor = decodePayload(actorToken(issuer));

        assertEquals("MEMBER", actor.get("mtype"));
        assertEquals(3, ((Number) actor.get("mver")).intValue());
        assertFalse(actor.containsKey("permissions"), "actor tokens must not carry a permission list (T-30)");
        assertFalse(actor.containsKey("pid"), "a token names a member or a principal, never both (T-5)");
    }

    @Test
    void identityTokensNameTheIdentityAsTheirVerifiedSubject(@TempDir Path tempDir) throws Exception {
        // Standard-link queue item 39, 39c, D263; plan D300: the FIRST_OWNER acceptance takes the identity token only
        // and reads the identity id from its verified subject, so a subject that is no identity id is the platform's
        // own error.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);

        AuthenticatedUser user = host(properties).validate(issuer.issueIdentityToken(
                new IdentityTokenRequest(21L, "owner@example.invalid", "owner", 1L)));

        assertEquals("21", user.getUserId());
        // What the runtime's identity-token policy asks for. An identity token names no role, and the host reads none
        // into it (convergence list point 45m-1).
        assertEquals(TokenType.IDENTITY, user.getTokenType());
        assertEquals("identity", user.getScope());
        assertNull(user.getTokenRole());
        assertTrue(user.getAllowedActions().contains("first_owner_accept"));
    }

    @Test
    void aTokenThatNamesNoTypeOrNoRoleIsRefusedAndNotReadAsAnActorsAccessToken(@TempDir Path tempDir)
            throws Exception {
        // Convergence list point 45m-1 (review item A5 a): every token the issuer signs names its type, and every one
        // but the identity token its role. The host read a token without them as an actor's access token.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        JwtValidator validator = host(properties);
        Map<String, String> tokens = Map.of(
                "actor", actorToken(issuer),
                "subject", subjectToken(keys, properties),
                "platform", platformToken(issuer),
                "bootstrap", issuer.issueBootstrapSetupToken(new JwtIssuerCapability.BootstrapSetupTokenRequest(
                        0L, 0L, "bootstrap@local.invalid", "Bootstrap Setup", List.of("bootstrap:status"),
                        1L, 300L, "session-jti")));

        for (Map.Entry<String, String> token : tokens.entrySet()) {
            assertNotNull(validator.validate(token.getValue()), token.getKey() + " as issued");
            for (String claim : List.of("token_type", "role")) {
                Map<String, Object> claims = decodePayload(token.getValue());
                claims.remove(claim);
                assertInvalid(validator, signed(keys, claims), token.getKey() + " without " + claim);
            }
        }
        // The identity token names its type only, and without it is no token the host knows either.
        Map<String, Object> identity = decodePayload(issuer.issueIdentityToken(
                new IdentityTokenRequest(21L, "owner@example.invalid", "owner", 1L)));
        identity.remove("token_type");
        assertInvalid(validator, signed(keys, identity), "identity without token_type");
    }

    @Test
    void aTokenThatNamesATypeOrARoleTheHostDoesNotKnowIsAnInvalidToken(@TempDir Path tempDir) throws Exception {
        // Convergence list point 45m-1: the host let such a token through as an IllegalArgumentException, which its
        // token filter does not catch, so the call failed instead of going on without a verified caller.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        JwtValidator validator = host(properties);
        String actor = actorToken(issuer);

        List<Map.Entry<String, Object>> unknowns = List.of(Map.entry("token_type", "superuser"),
                Map.entry("role", "root"), Map.entry("token_type", 7), Map.entry("role", List.of("actor")));
        for (Map.Entry<String, Object> unknown : unknowns) {
            Map<String, Object> claims = decodePayload(actor);
            claims.put(unknown.getKey(), unknown.getValue());
            assertInvalid(validator, signed(keys, claims), unknown.toString());
        }
    }

    @Test
    void aTokenOfATypeThatThePlatformSignsNoMoreIsRefused(@TempDir Path tempDir) throws Exception {
        // Convergence list point 45q-3: the platform signs no refresh token, the hosted login's are random values it
        // keeps itself. The host took a signed token of that type for a verified caller. Nor does it sign the challenge
        // any more that an administrator got for the right password.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        JwtValidator validator = host(properties);
        Map<String, Object> claims = decodePayload(platformToken(issuer));

        assertEquals(TokenType.ACCESS, validator.validate(signed(keys, claims)).getTokenType());
        for (String gone : List.of("refresh", "mfa_challenge")) {
            claims.put("token_type", gone);
            assertInvalid(validator, signed(keys, claims), gone);
        }
    }

    @Test
    void anIdentityTokenThatNamesARoleIsRefused(@TempDir Path tempDir) throws Exception {
        // Convergence list point 45m-1: an identity token is for no tenant role yet, so it names none (multi-tenant
        // §8), and the host does not take one that does as an actor's or anybody's.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        JwtValidator validator = host(properties);
        Map<String, Object> claims = decodePayload(issuer.issueIdentityToken(
                new IdentityTokenRequest(21L, "owner@example.invalid", "owner", 1L)));

        assertEquals(TokenType.IDENTITY, validator.validate(signed(keys, claims)).getTokenType());
        claims.put("role", "actor");
        assertInvalid(validator, signed(keys, claims), "identity with a role");
    }

    private static void assertInvalid(JwtValidator validator, String token, String what) {
        assertRefused(validator, token, Reason.INVALID, what);
    }

    private static void assertRefused(JwtValidator validator, String token, Reason reason, String what) {
        JwtValidator.JwtValidationException refused = assertThrows(JwtValidator.JwtValidationException.class,
                () -> validator.validate(token), what);
        assertEquals(reason, refused.getReason(), what);
    }

    @Test
    void identityTokensAreAcceptedForAnIdentityOfAnyTokenVersionUntilItRises(@TempDir Path tempDir) throws Exception {
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        IdentityAccountCapability identities = org.mockito.Mockito.mock(IdentityAccountCapability.class);
        org.mockito.Mockito.when(identities.getTokenVersion(21L)).thenReturn(3L);
        JwtValidator validator = new JwtValidator(properties, identities,
                org.mockito.Mockito.mock(TenantAccessCapability.class));

        String token = issuer.issueIdentityToken(
                new IdentityTokenRequest(21L, "owner@example.invalid", "owner", 3L));

        AuthenticatedUser user = validator.validate(token);
        assertEquals("21", user.getUserId());
        assertEquals(3L, user.getTokenVersion());

        org.mockito.Mockito.when(identities.getTokenVersion(21L)).thenReturn(4L);
        assertThrows(JwtValidator.JwtValidationException.class, () -> validator.validate(token),
                "a new password ends the identity tokens issued before it");
    }

    @Test
    void sessionAccessTokensCarryTheAuthenticationEventForAtMostFifteenMinutes(@TempDir Path tempDir)
            throws Exception {
        JwtProperties properties = new JwtProperties();
        assertEquals(Duration.ofMinutes(15), Duration.ofSeconds(properties.getAccessTokenExpirationSeconds()));
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        properties.setAccessTokenExpirationSeconds(3600L);
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        Instant authTime = Instant.parse("2026-10-23T09:00:00Z");

        IssuedToken token = issuer.issueActorAccessToken(new ActorTokenRequest(
                21L, "staff@example.invalid", "staff", 42L, 7L, "MEMBER",
                List.of("MEMBER"), 1L, "ctx-actor", 3L),
                new AuthenticationContext("brix:aal2", List.of("pwd", "otp"), authTime, "sid-1"));

        Map<String, Object> claims = decodePayload(token.value());
        assertEquals("brix:aal2", claims.get("acr"));
        assertEquals(List.of("pwd", "otp"), claims.get("amr"));
        assertEquals(authTime.getEpochSecond(), ((Number) claims.get("auth_time")).longValue());
        assertEquals("sid-1", claims.get("sid"));
        assertEquals("brix-actor", claims.get("aud"));
        assertFalse(claims.containsKey("permissions"));
        long lifetime = ((Number) claims.get("exp")).longValue() - ((Number) claims.get("iat")).longValue();
        assertEquals(JwtIssuerCapability.MAX_SESSION_ACCESS_TOKEN_SECONDS, lifetime);
        assertEquals(Duration.ofSeconds(lifetime), Duration.between(token.issuedAt(), token.expiresAt()));
        assertEquals("21", host(properties).validate(token.value()).getUserId());
    }

    @Test
    void aPlatformLoginsAccessTokenCarriesTheRoleTheCatalogAndThePasskeyAndNamesNoTenant(@TempDir Path tempDir)
            throws Exception {
        // Super-admin §7 and BRX-SA-AUTH-001, identity-auth BRX-IA-SESSION-001: the whole token, written out.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        properties.setAccessTokenExpirationSeconds(3600L);
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        Instant authTime = Instant.parse("2026-12-28T09:00:00Z");
        PlatformAccessTokenRequest administrator = new PlatformAccessTokenRequest(
                42L, "admin@example.invalid", "platform-admin", "PLATFORM_SUPER_ADMIN", 7L);
        AuthenticationContext passkey = new AuthenticationContext(
                "brix:aal2-phr", List.of("hwk", "user"), authTime, "sid-1");

        IssuedToken token = issuer.issuePlatformAccessToken(administrator, passkey);

        Map<String, Object> claims = decodePayload(token.value());
        assertEquals(Set.of("iss", "aud", "sub", "username", "email", "tv", "jti", "iat", "nbf", "exp", "token_type",
                "role", "scope", "platform_role", "permissions", "acr", "amr", "auth_time", "sid"), claims.keySet());
        assertEquals("42", claims.get("sub"));
        assertEquals(properties.getAudience(), claims.get("aud"));
        assertEquals("PLATFORM", claims.get("scope"));
        assertEquals("PLATFORM_SUPER_ADMIN", claims.get("platform_role"));
        assertEquals(PlatformPermissions.defaultPermissionsFor("PLATFORM_SUPER_ADMIN"), claims.get("permissions"));
        assertEquals("brix:aal2-phr", claims.get("acr"));
        assertEquals(List.of("hwk", "user"), claims.get("amr"));
        assertEquals(authTime.getEpochSecond(), ((Number) claims.get("auth_time")).longValue());
        assertEquals("sid-1", claims.get("sid"));
        assertEquals(Duration.ofMinutes(15), Duration.between(token.issuedAt(), token.expiresAt()));
        properties.setAccessTokenExpirationSeconds(300L);
        IssuedToken shorter = issuer.issuePlatformAccessToken(administrator, passkey);
        assertEquals(Duration.ofMinutes(5), Duration.between(shorter.issuedAt(), shorter.expiresAt()));

        AuthenticatedUser user = host(properties).validate(token.value());
        assertEquals("42", user.getUserId());
        assertEquals(TokenRole.PLATFORM_ADMIN, user.getTokenRole());
        assertEquals(PlatformPermissions.defaultPermissionsFor("PLATFORM_SUPER_ADMIN"), user.getPermissions());
        assertNull(user.getTenantId());
        assertEquals("brix:aal2-phr", user.getAcr());
        assertEquals(authTime, user.getAuthTime());
        assertEquals(List.of(), decodePayload(issuer.issuePlatformAccessToken(new PlatformAccessTokenRequest(
                42L, null, null, "BOOTSTRAP", 7L), passkey).value()).get("permissions"), "no role of the catalog");
    }

    @Test
    void aTokenThatDoesNotSayWhenItsHolderProvedWhoTheyAreNamesNoTime(@TempDir Path tempDir) throws Exception {
        // Root BRX-RS-SECURITY-015: the runtime then asks them to confirm who they are. The token itself stays valid.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtValidator validator = host(properties);

        Map<String, Object> without = platformClaims(properties);
        without.remove("auth_time");
        assertNull(validator.validate(signed(keys, without)).getAuthTime());
        for (Object unreadable : List.of("lately", "1767052800", List.of(1767052800L), Long.MAX_VALUE, 1.5e300)) {
            Map<String, Object> claims = platformClaims(properties);
            claims.put("auth_time", unreadable);
            assertNull(validator.validate(signed(keys, claims)).getAuthTime(), String.valueOf(unreadable));
        }
        // A tenant's token says both as well.
        AuthenticatedUser subject = validator.validate(subjectToken(keys, properties));
        assertEquals("brix:aal2", subject.getAcr());
        assertNotNull(subject.getAuthTime());
    }

    @Test
    void aPlatformLoginWithoutAPasskeyGetsNoAccessToken(@TempDir Path tempDir) throws Exception {
        // Root S-19, super-admin BRX-SA-AUTH-003.
        JwtProperties properties = new JwtProperties();
        properties.setPrivateKeyPath(writeKeys(tempDir).privateKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        PlatformAccessTokenRequest administrator = new PlatformAccessTokenRequest(
                42L, "admin@example.invalid", "platform-admin", "PLATFORM_SUPER_ADMIN", 7L);

        for (String acr : List.of("brix:aal1", "brix:aal2", "brix:aal2-phr2", "phr")) {
            AuthenticationContext weaker = new AuthenticationContext(acr, List.of("pwd", "otp"), Instant.now(), "sid-1");
            assertThrows(IllegalArgumentException.class,
                    () -> issuer.issuePlatformAccessToken(administrator, weaker), acr);
        }
    }

    @Test
    void everyTokenNamesThePublishedPublicKey(@TempDir Path tempDir) throws Exception {
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);

        String token = actorToken(issuer);
        List<?> jwks = (List<?>) issuer.publicJwkSet().get("keys");
        Map<?, ?> jwk = (Map<?, ?>) jwks.get(0);
        Map<String, Object> header = decodePart(token, 0);

        assertEquals(1, jwks.size());
        assertEquals(jwk.get("kid"), header.get("kid"));
        assertEquals("RS256", header.get("alg"));
        assertEquals("RSA", jwk.get("kty"));
        assertEquals("sig", jwk.get("use"));
        for (String privateMember : List.of("d", "p", "q", "dp", "dq", "qi")) {
            assertFalse(jwk.containsKey(privateMember), "JWKS must not publish " + privateMember);
        }
        RSAPublicKey published = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(
                new BigInteger(1, Base64.getUrlDecoder().decode((String) jwk.get("n"))),
                new BigInteger(1, Base64.getUrlDecoder().decode((String) jwk.get("e")))));
        String[] parts = token.split("\\.");
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(published);
        signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertTrue(signature.verify(Base64.getUrlDecoder().decode(parts[2])));
    }

    @Test
    void idTokensCarryTheClientNonceAndAuthenticationEvent(@TempDir Path tempDir) throws Exception {
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        AuthenticationContext authentication = new AuthenticationContext(
                "brix:aal2", List.of("pwd", "otp"), Instant.parse("2026-10-23T09:00:00Z"), "sid-1");

        IssuedToken idToken = issuer.issueOidcIdToken(new OidcIdTokenRequest(
                "https://login.example.invalid", "21", "tenant-console", "nonce-1", authentication,
                Map.of("cid", "ctx-actor")));

        Map<String, Object> claims = decodePayload(idToken.value());
        assertEquals("https://login.example.invalid", claims.get("iss"));
        assertEquals("21", claims.get("sub"));
        assertEquals("tenant-console", claims.get("aud"));
        assertEquals("tenant-console", claims.get("azp"));
        assertEquals("nonce-1", claims.get("nonce"));
        assertEquals("sid-1", claims.get("sid"));
        assertEquals("ctx-actor", claims.get("cid"));
        assertFalse(claims.containsKey("token_type"), "ID tokens are not access tokens");
        assertThrows(IllegalArgumentException.class, () -> new OidcIdTokenRequest(
                "https://login.example.invalid", "21", "tenant-console", null, authentication,
                Map.of("sub", "someone-else")));
    }

    @Test
    void idTokensAreNeverAcceptedAsAccessTokens(@TempDir Path tempDir) throws Exception {
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        JwtValidator validator = host(properties);
        AuthenticationContext authentication = new AuthenticationContext(
                "brix:aal2", List.of("pwd", "otp"), Instant.now(), "sid-1");

        // identity-auth IA-6: an ID token is meant for one client and is no access token, even
        // when it names the access-token issuer.
        for (String idTokenIssuer : List.of(properties.getIssuer(), "https://login.example.invalid")) {
            IssuedToken idToken = issuer.issueOidcIdToken(new OidcIdTokenRequest(
                    idTokenIssuer, "21", "tenant-console", "nonce-1", authentication, Map.of("cid", "ctx-actor")));
            assertThrows(JwtValidator.JwtValidationException.class, () -> validator.validate(idToken.value()));
        }
    }

    @Test
    void aBootstrapSetupTokenIsTheSessionItNames(@TempDir Path tempDir) throws Exception {
        // Standard-link plan point 10b-7a (D96): the host verifies the token and names its session by the jti. No
        // identity stands behind it (super-admin 4.0.1 BRX-SA-BOOT-003), so the token-version check does not apply,
        // while it still applies to every other token.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        IdentityAccountCapability nobody = org.mockito.Mockito.mock(IdentityAccountCapability.class);
        org.mockito.Mockito.when(nobody.getTokenVersion(org.mockito.ArgumentMatchers.anyLong()))
                .thenThrow(new IllegalArgumentException("Identity not found"));
        JwtValidator validator = new JwtValidator(properties, nobody,
                org.mockito.Mockito.mock(TenantAccessCapability.class));

        String token = issuer.issueBootstrapSetupToken(new JwtIssuerCapability.BootstrapSetupTokenRequest(
                0L, 0L, "bootstrap@local.invalid", "Bootstrap Setup",
                List.of("bootstrap:status", "bootstrap:create-first-admin"),
                1L, 300L, "session-jti"));
        AuthenticatedUser session = validator.validate(token);

        assertEquals("session-jti", session.getUserId());
        assertEquals(TokenType.BOOTSTRAP_SETUP, session.getTokenType());
        assertEquals(TokenRole.BOOTSTRAP, session.getTokenRole());
        assertEquals("BOOTSTRAP", session.getScope());
        // The role claims, written out: Bootstrap is no platform role, yet the token keeps carrying this value.
        assertEquals("BOOTSTRAP", decodePayload(token).get("platform_role"));
        assertEquals(List.of("BOOTSTRAP"), decodePayload(token).get("roles"));
        assertEquals(300L, ((Number) decodePayload(token).get("exp")).longValue()
                - ((Number) decodePayload(token).get("iat")).longValue(), "it lasts as long as was asked for");
        assertEquals(List.of("bootstrap:status", "bootstrap:create-first-admin"), session.getPermissions());
        assertEquals(null, session.getTenantId());
        org.mockito.Mockito.verify(nobody, org.mockito.Mockito.never()).getTokenVersion(org.mockito.ArgumentMatchers.anyLong());

        assertInvalid(validator, platformToken(issuer), "an administrator whom nobody knows");
    }

    @Test
    void aTokenThatOnlyClaimsToBeABootstrapSessionIsRefused(@TempDir Path tempDir) throws Exception {
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtValidator validator = host(properties);

        assertEquals("session-jti", validator.validate(signed(keys, bootstrapClaims(properties))).getUserId());
        for (Map.Entry<String, Object> wrong : List.of(
                Map.entry("role", (Object) "platform-admin"),
                Map.entry("scope", (Object) "PLATFORM"),
                Map.entry("jti", (Object) " "),
                Map.entry("tid", (Object) "42"),
                Map.entry("mid", (Object) "7"))) {
            Map<String, Object> claims = bootstrapClaims(properties);
            claims.put(wrong.getKey(), wrong.getValue());
            assertThrows(JwtValidator.JwtValidationException.class, () -> validator.validate(signed(keys, claims)),
                    wrong.getKey());
        }
        Map<String, Object> withoutJti = bootstrapClaims(properties);
        withoutJti.remove("jti");
        assertThrows(JwtValidator.JwtValidationException.class, () -> validator.validate(signed(keys, withoutJti)));
        // tenant_id is no claim of the contract (45m-3): a session that carries it is the session and names no tenant.
        Map<String, Object> withTenantId = bootstrapClaims(properties);
        withTenantId.put("tenant_id", "42");
        AuthenticatedUser session = validator.validate(signed(keys, withTenantId));
        assertEquals("session-jti", session.getUserId());
        assertNull(session.getTenantId());
    }

    @Test
    void aPlatformAdministratorsTokenThatNamesATenantIsRefused(@TempDir Path tempDir) throws Exception {
        // Super-admin BRX-SA-AUTH-001, BRX-SA-TENANT-002.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtValidator validator = host(properties);

        assertEquals("42", validator.validate(signed(keys, platformClaims(properties))).getUserId());
        for (String claim : List.of("tid", "mid", "pid")) {
            for (Object value : List.of("7", 7, "", false, List.of())) {
                Map<String, Object> claims = platformClaims(properties);
                claims.put(claim, value);
                assertInvalid(validator, signed(keys, claims), claim + "=" + value);
            }
        }
    }

    @Test
    void aPlatformAdministratorsTokenWithoutAPasskeyIsRefused(@TempDir Path tempDir) throws Exception {
        // Root S-19, super-admin BRX-SA-AUTH-003. Whoever signed in with a password and a code got a token that named
        // neither level nor method, and a host of the version before may have issued one a moment ago.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtValidator validator = host(properties);

        for (String key : List.of("hwk", "swk")) {
            Map<String, Object> passkey = platformClaims(properties);
            passkey.put("amr", List.of(key, "user"));
            assertEquals("42", validator.validate(signed(keys, passkey)).getUserId(), key);
        }
        Map<String, Object> password = platformClaims(properties);
        password.keySet().removeAll(List.of("acr", "amr", "auth_time", "sid"));
        password.put("mfa", "TOTP");
        assertInvalid(validator, signed(keys, password), "a password and a code");
        for (String claim : List.of("acr", "amr")) {
            Map<String, Object> without = platformClaims(properties);
            without.remove(claim);
            assertInvalid(validator, signed(keys, without), "without " + claim);
        }
        for (Object level : List.of("brix:aal2", "brix:aal1", "phr", "", 2, List.of("brix:aal2-phr"), "BRIX:AAL2-PHR")) {
            Map<String, Object> weaker = platformClaims(properties);
            weaker.put("acr", level);
            assertInvalid(validator, signed(keys, weaker), "acr=" + level);
        }
        for (Object methods : List.of(List.of("pwd", "otp"), List.of("user"), List.of(), List.of("HWK"), "hwk",
                Map.of("hwk", true))) {
            Map<String, Object> noKey = platformClaims(properties);
            noKey.put("amr", methods);
            assertInvalid(validator, signed(keys, noKey), "amr=" + methods);
        }
        // Staff sign in with a password and a code: only the platform's tokens ask for a passkey.
        assertEquals(TokenRole.SUBJECT, validator.validate(subjectToken(keys, properties)).getTokenRole());
    }

    @Test
    void aTokenIsReadAsARequestIs(@TempDir Path tempDir) throws Exception {
        // Standard-link plan §11.1, point 20a: the host's reader keeps no name for the next time, and takes none twice.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtValidator validator = host(properties);
        Map<String, Object> claims = platformClaims(properties);
        claims.put("permissions", List.of(Map.of("a name of the caller's", true)));

        // Of all the names in a token only those within a claim come back out: a reader that keeps them gives the same one.
        assertNotSame(nameInAPermission(validator.validate(signed(keys, claims))),
            nameInAPermission(validator.validate(signed(keys, claims))));

        String twice = "{\"alg\":\"RS256\",\"typ\":\"JWT\",\"typ\":\"JWT\"}";
        assertRefused(validator, signed(keys, twice, platformClaims(properties)), Reason.MALFORMED, twice);
        assertRefused(validator, signed(keys, "[]", platformClaims(properties)), Reason.MALFORMED, "no object");
        assertRefused(validator, signed(keys, "null", platformClaims(properties)), Reason.MALFORMED, "null");
        String more = "{\"alg\":\"RS256\"} x";
        assertRefused(validator, signed(keys, more, platformClaims(properties)), Reason.MALFORMED, more);
        String subTwice = "{\"sub\":\"41\"," + objectMapper.writeValueAsString(platformClaims(properties)).substring(1);
        assertRefused(validator, signed(keys, RS256, subTwice), Reason.UNSUPPORTED, subTwice);
    }

    @Test
    void aForgedOrExpiredTokenIsRefused(@TempDir Path tempDir) throws Exception {
        // Standard-link plan §11.1, point 20a: what the reader reads decides which key, whose token and until when.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtValidator validator = host(properties);
        Map<String, Object> claims = platformClaims(properties);
        String[] good = signed(keys, claims).split("\\.");
        assertEquals("42", validator.validate(String.join(".", good)).getUserId());

        claims.put("exp", Instant.now().getEpochSecond() - properties.getClockSkewSeconds() - 5);
        assertRefused(validator, signed(keys, claims), Reason.EXPIRED, "expired");
        claims = platformClaims(properties);
        claims.put("iss", "https://login.example.invalid");
        assertRefused(validator, signed(keys, claims), Reason.INVALID, "another issuer");
        claims = platformClaims(properties);
        claims.put("sub", "43");
        String changed = signed(keys, claims).split("\\.")[1];
        assertRefused(validator, good[0] + "." + changed + "." + good[2], Reason.INVALID_SIGNATURE, "changed");
        assertRefused(validator, encoded("{\"alg\":\"none\"}") + "." + good[1] + ".", Reason.UNSUPPORTED, "unsigned");
        // The public key, which everybody may have, used as a shared secret.
        String input = encoded("{\"alg\":\"HS256\"}") + "." + good[1];
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(Files.readAllBytes(keys.publicKeyPath()), "HmacSHA256"));
        assertRefused(validator, input + "." + encoded(mac.doFinal(input.getBytes(StandardCharsets.US_ASCII))),
            Reason.UNSUPPORTED, "signed with the public key");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void whatACallerWritesIntoATokenStaysOutOfTheLog(@TempDir Path tempDir, CapturedOutput log) throws Exception {
        // Standard-link plan §11.1, point 20a: the library's messages repeat the token's header.
        JwtProperties properties = new JwtProperties();
        properties.setPublicKeyPath(writeKeys(tempDir).publicKeyPath().toUri().toString());
        JwtValidator validator = host(properties);

        for (String header : List.of("{\"alg\":\"none\",\"x\":\"\\na line of the caller\"}",
                "{\"alg\":\"a line of the caller\"}", "{\"a line of the caller\":1,\"a line of the caller\":2}",
                "a line of the caller")) {
            assertThrows(JwtValidator.JwtValidationException.class,
                () -> validator.validate(encoded(header) + "." + encoded("{}") + "."), header);
        }

        assertTrue(log.getOut().contains("Unsupported token"), log.getOut());
        assertFalse(log.getOut().contains("a line of the caller"), log.getOut());
    }

    @Test
    void aPrefixAloneIsNoToken(@TempDir Path tempDir) throws Exception {
        JwtProperties properties = new JwtProperties();
        properties.setPublicKeyPath(writeKeys(tempDir).publicKeyPath().toUri().toString());

        assertRefused(host(properties), "Bearer  ", Reason.EMPTY, "blank");
    }

    private static Object nameInAPermission(AuthenticatedUser user) {
        List<?> permissions = user.getPermissions();
        return ((Map<?, ?>) permissions.get(0)).keySet().iterator().next();
    }

    @Test
    void aHostVerifiesTokensOnlyWithItsIdentityAndTenantModules(@TempDir Path tempDir) throws Exception {
        // Convergence list point 45m-2 (finding N12 of 45i's review): without either module the host skipped, without a
        // word, the checks that end a token before it expires: a password change, a member or a principal disabled.
        JwtProperties properties = new JwtProperties();
        properties.setPublicKeyPath(writeKeys(tempDir).publicKeyPath().toUri().toString());
        IdentityAccountCapability identities = org.mockito.Mockito.mock(IdentityAccountCapability.class);
        TenantAccessCapability tenants = org.mockito.Mockito.mock(TenantAccessCapability.class);

        assertThrows(NullPointerException.class, () -> new JwtValidator(properties, null, tenants), "no identities");
        assertThrows(NullPointerException.class, () -> new JwtValidator(properties, identities, null), "no tenants");
    }

    @Test
    void anActorsOrASubjectsTokenWithoutItsContextIsRefused(@TempDir Path tempDir) throws Exception {
        // Convergence list point 45m-2 (review item A5 b): the tenant owner finds the member or the principal by the
        // token's context and checks it is still active, at the token's authorization version (multi-tenant §8.1 item
        // 5). A token without its context skipped the check.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        JwtValidator validator = host(properties);
        Map<String, String> tokens = Map.of(
                "actor", actorToken(issuer),
                "subject", subjectToken(keys, properties));

        for (Map.Entry<String, String> token : tokens.entrySet()) {
            assertNotNull(validator.validate(token.getValue()), token.getKey() + " as issued");
            Map<String, Object> claims = decodePayload(token.getValue());
            claims.remove("cid");
            assertInvalid(validator, signed(keys, claims), token.getKey() + " without cid");
            claims.put("cid", " ");
            assertInvalid(validator, signed(keys, claims), token.getKey() + " with a blank cid");
        }
    }

    @Test
    void aTokenHoldsOnlyForTheMemberOrThePrincipalThatItsContextIs(@TempDir Path tempDir) throws Exception {
        // multi-tenant §8.1 items 3 to 5, §8.2, T-5, T-11: the audience and the scope keep the two kinds of token
        // apart, a token names a member or a principal and never both, and the tenant owner's record of its context
        // decides: whose it is, and at which authorization version.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtValidator validator = host(properties);
        String actor = actorToken(new JwtIssuerCapabilityImpl(properties, objectMapper));
        String subject = subjectToken(keys, properties);

        for (Map.Entry<String, Object> stale : List.<Map.Entry<String, Object>>of(
                Map.entry("mver", 2L), Map.entry("mver", 4L), Map.entry("mid", "8"), Map.entry("sub", "22"),
                Map.entry("tid", "43"), Map.entry("cid", "ctx-subject"))) {
            assertRefused(validator, changed(keys, actor, stale), Reason.REVOKED, "actor with " + stale);
        }
        for (Map.Entry<String, Object> stale : List.<Map.Entry<String, Object>>of(
                Map.entry("pver", 1L), Map.entry("pver", 3L), Map.entry("pid", "8"), Map.entry("sub", "32"),
                Map.entry("tid", "43"), Map.entry("cid", "ctx-actor"))) {
            assertRefused(validator, changed(keys, subject, stale), Reason.REVOKED, "subject with " + stale);
        }
        for (Map.Entry<String, Object> mixed : List.<Map.Entry<String, Object>>of(
                Map.entry("aud", JwtIssuerCapability.AUDIENCE_SUBJECT), Map.entry("scope", "subject"),
                Map.entry("role", "subject"), Map.entry("pid", "9"))) {
            assertInvalid(validator, changed(keys, actor, mixed), "actor with " + mixed);
        }
        for (Map.Entry<String, Object> mixed : List.<Map.Entry<String, Object>>of(
                Map.entry("aud", JwtIssuerCapability.AUDIENCE_ACTOR), Map.entry("scope", "actor"),
                Map.entry("role", "actor"), Map.entry("mid", "7"))) {
            assertInvalid(validator, changed(keys, subject, mixed), "subject with " + mixed);
        }
        assertEquals("7", validator.validate(actor).getMemberId());
        assertEquals("9", validator.validate(subject).getPrincipalId());
    }

    @Test
    void aTokenWithoutItsIdentitysTokenVersionOrWhoseSubjectIsNoIdentityIsRefused(@TempDir Path tempDir)
            throws Exception {
        // Convergence list point 45m-2 (review item A5 b): every token but the bootstrap session names its identity by
        // number and that identity's token version, and a new password ends the tokens issued before it (A3). A token
        // without the version, or whose subject is no number, skipped the check.
        JwtProperties properties = new JwtProperties();
        TestKeys keys = writeKeys(tempDir);
        properties.setPrivateKeyPath(keys.privateKeyPath().toUri().toString());
        properties.setPublicKeyPath(keys.publicKeyPath().toUri().toString());
        JwtIssuerCapabilityImpl issuer = new JwtIssuerCapabilityImpl(properties, objectMapper);
        JwtValidator validator = host(properties);
        Map<String, String> tokens = Map.of(
                "actor", actorToken(issuer),
                "subject", subjectToken(keys, properties),
                "identity", issuer.issueIdentityToken(
                        new IdentityTokenRequest(21L, "owner@example.invalid", "owner", 1L)),
                "platform", platformToken(issuer));

        for (Map.Entry<String, String> token : tokens.entrySet()) {
            assertNotNull(validator.validate(token.getValue()), token.getKey() + " as issued");
            Map<String, Object> claims = decodePayload(token.getValue());
            claims.remove("tv");
            assertInvalid(validator, signed(keys, claims), token.getKey() + " without tv");
            claims = decodePayload(token.getValue());
            claims.put("tv", String.valueOf(claims.get("tv")));
            assertInvalid(validator, signed(keys, claims), token.getKey() + " whose tv is no number");
            claims = decodePayload(token.getValue());
            claims.put("sub", "admin");
            assertInvalid(validator, signed(keys, claims), token.getKey() + " whose subject is no number");
            claims.remove("sub");
            assertInvalid(validator, signed(keys, claims), token.getKey() + " without sub");
        }
        // A bootstrap session has no identity behind it (super-admin 4.0.1 BRX-SA-BOOT-003): the jti names it.
        Map<String, Object> session = bootstrapClaims(properties);
        session.remove("tv");
        session.put("sub", "bootstrap");
        assertEquals("session-jti", validator.validate(signed(keys, session)).getUserId());
    }

    /**
     * The validator of a host with the identity and the tenant module, whose identities are all at token version 0 and
     * whose contexts are those of {@link #actorToken} and {@link #subjectToken}.
     */
    private static JwtValidator host(JwtProperties properties) {
        IdentityAccountCapability identities = org.mockito.Mockito.mock(IdentityAccountCapability.class);
        TenantAccessCapability tenants = org.mockito.Mockito.mock(TenantAccessCapability.class);
        org.mockito.Mockito.when(tenants.findMembershipByContext(42L, "ctx-actor")).thenReturn(Optional.of(
                new TenantAccessCapability.TenantMembershipRecord(7L, 42L, "acme", "Acme", 21L, "MEMBER", "ACTIVE",
                        Instant.EPOCH, "ctx-actor", 3L)));
        org.mockito.Mockito.when(tenants.findPrincipalshipByContext(42L, "ctx-subject")).thenReturn(Optional.of(
                new TenantAccessCapability.TenantPrincipalRecord(9L, 42L, "acme", "Acme", 31L, "CUSTOMER", "Patient",
                        "ACTIVE", Instant.EPOCH, "ctx-subject", 2L)));
        return new JwtValidator(properties, identities, tenants);
    }

    /** The access token of member 7 of tenant 42, as the hosted login gets it. */
    private static String actorToken(JwtIssuerCapability issuer) {
        return issuer.issueActorAccessToken(new ActorTokenRequest(
                21L, "staff@example.invalid", "staff", 42L, 7L, "MEMBER",
                List.of("MEMBER"), 1L, "ctx-actor", 3L),
                new AuthenticationContext("brix:aal2", List.of("pwd", "otp"), Instant.now(), "sid-1")).value();
    }

    /** The access token of an administrator who signed in with a passkey, as the hosted login gets it. */
    private static String platformToken(JwtIssuerCapability issuer) {
        return issuer.issuePlatformAccessToken(new PlatformAccessTokenRequest(
                42L, "admin@example.invalid", "platform-admin", "PLATFORM_SUPER_ADMIN", 7L),
                new AuthenticationContext("brix:aal2-phr", List.of("hwk", "user"), Instant.now(), "sid-1")).value();
    }

    /** The same token with one claim changed. */
    private String changed(TestKeys keys, String token, Map.Entry<String, Object> claim) throws Exception {
        Map<String, Object> claims = decodePayload(token);
        claims.put(claim.getKey(), claim.getValue());
        return signed(keys, claims);
    }

    /**
     * The access token of principal 9 of tenant 42: the Subject claims of multi-tenant §8 but tcode and uid, and the
     * authentication event. The host verifies such a token, and nothing issues one yet (convergence list point
     * 45v-10), so the test signs it.
     */
    private String subjectToken(TestKeys keys, JwtProperties properties) throws Exception {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", properties.getIssuer());
        claims.put("aud", JwtIssuerCapability.AUDIENCE_SUBJECT);
        claims.put("sub", "31");
        claims.put("jti", "subject-jti");
        claims.put("tv", 1L);
        claims.put("token_type", "access");
        claims.put("role", "subject");
        claims.put("scope", "subject");
        claims.put("tid", "42");
        claims.put("cid", "ctx-subject");
        claims.put("pid", "9");
        claims.put("ptype", "CUSTOMER");
        claims.put("pver", 2L);
        claims.put("acr", "brix:aal2");
        claims.put("amr", List.of("pwd", "otp"));
        claims.put("auth_time", now);
        claims.put("sid", "sid-2");
        claims.put("iat", now);
        claims.put("nbf", now);
        claims.put("exp", now + 300);
        return signed(keys, claims);
    }

    private static Map<String, Object> platformClaims(JwtProperties properties) {
        Map<String, Object> claims = bootstrapClaims(properties);
        claims.put("sub", "42");
        claims.put("jti", "platform-jti");
        claims.put("token_type", "access");
        claims.put("role", "platform-admin");
        claims.put("scope", "PLATFORM");
        claims.put("permissions", List.of("platform:audit:read"));
        claims.put("acr", "brix:aal2-phr");
        claims.put("amr", List.of("hwk", "user"));
        claims.put("auth_time", claims.get("iat"));
        claims.put("sid", "sid-1");
        return claims;
    }

    private static Map<String, Object> bootstrapClaims(JwtProperties properties) {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", "0");
        claims.put("iss", properties.getIssuer());
        claims.put("aud", properties.getAudience());
        claims.put("jti", "session-jti");
        claims.put("tv", 1L);
        claims.put("token_type", "BOOTSTRAP_SETUP");
        claims.put("role", "bootstrap");
        claims.put("scope", "BOOTSTRAP");
        claims.put("permissions", List.of("bootstrap:create-first-admin"));
        claims.put("iat", now);
        claims.put("nbf", now);
        claims.put("exp", now + 300);
        return claims;
    }

    private String signed(TestKeys keys, Map<String, Object> claims) throws Exception {
        return signed(keys, RS256, claims);
    }

    private String signed(TestKeys keys, String header, Map<String, Object> claims) throws Exception {
        return signed(keys, header, objectMapper.writeValueAsString(claims));
    }

    private static String encoded(String text) {
        return encoded(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String encoded(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String signed(TestKeys keys, String header, String payload) throws Exception {
        String pem = Files.readString(keys.privateKeyPath(), StandardCharsets.US_ASCII)
                // Strips the PEM header from a key the test generated.
                .replace("-----BEGIN PRIVATE KEY-----", "") // gitleaks:allow
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
        java.security.PrivateKey key = KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
        String input = encoded(header) + "." + encoded(payload);
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(key);
        signature.update(input.getBytes(StandardCharsets.US_ASCII));
        return input + "." + encoded(signature.sign());
    }

    private Map<String, Object> decodePart(String token, int index) throws Exception {
        String json = new String(Base64.getUrlDecoder().decode(token.split("\\.")[index]), StandardCharsets.UTF_8);
        return objectMapper.readValue(json, new TypeReference<>() {});
    }

    private TestKeys writeKeys(Path tempDir) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();

        String privateBody = Base64.getMimeEncoder(64, new byte[] {'\n'})
                .encodeToString(keyPair.getPrivate().getEncoded());
        Path privateKeyPath = tempDir.resolve("jwt-private.pem");
        Files.writeString(
                privateKeyPath,
                // Only the PEM header and footer around the key the test just generated.
                "-----BEGIN PRIVATE KEY-----\n" + privateBody + "\n-----END PRIVATE KEY-----\n", // gitleaks:allow
                StandardCharsets.US_ASCII);

        String publicBody = Base64.getMimeEncoder(64, new byte[] {'\n'})
                .encodeToString(keyPair.getPublic().getEncoded());
        Path publicKeyPath = tempDir.resolve("jwt-public.pem");
        Files.writeString(
                publicKeyPath,
                "-----BEGIN PUBLIC KEY-----\n" + publicBody + "\n-----END PUBLIC KEY-----\n",
                StandardCharsets.US_ASCII);

        return new TestKeys(privateKeyPath, publicKeyPath);
    }

    private Map<String, Object> decodePayload(String token) throws Exception {
        String[] parts = token.split("\\.");
        String json = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        return objectMapper.readValue(json, new TypeReference<>() {});
    }

    private record TestKeys(Path privateKeyPath, Path publicKeyPath) {
    }
}
