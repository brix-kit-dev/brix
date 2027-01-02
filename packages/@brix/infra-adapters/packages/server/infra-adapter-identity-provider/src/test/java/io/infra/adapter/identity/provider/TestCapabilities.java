package io.infra.adapter.identity.provider;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

import org.apache.tomcat.util.http.InvalidParameterException;
import org.slf4j.MDC;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import io.runtime.sdk.capability.BootstrapSessionCapability;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.PasswordCapability;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.StateStoreCapability;
import io.runtime.sdk.capability.TenantAccessCapability;
import io.runtime.sdk.error.BrixException;
import io.runtime.sdk.error.ErrorCategory;
import io.runtime.sdk.error.ErrorCode;
import tools.jackson.databind.json.JsonMapper;

/** In-memory Layer 2A capabilities for the identity provider tests. */
@Configuration(proxyBeanMethods = false)
class TestCapabilities {

    static final long STAFF_ID = 21L;
    static final String STAFF_EMAIL = "staff@example.test";
    static final String STAFF_PASSWORD = "correct horse battery";
    static final long TENANT_ID = 42L;
    static final String CONTEXT_ID = context("ctx-staff");
    /** Staff of two tenants (multi-tenant §9.3 selection, T-26 switching). */
    static final long MULTI_ID = 22L;
    static final String MULTI_EMAIL = "multi@example.test";
    static final long OTHER_TENANT_ID = 43L;
    static final String MULTI_CONTEXT_A = context("ctx-multi-a");
    static final String MULTI_CONTEXT_B = context("ctx-multi-b");
    static final String OWNER_CONTEXT = context("ctx-owner-elsewhere");
    /** Another person's Actor context, never reachable by the staff above. */
    static final String FOREIGN_CONTEXT = context("ctx-foreign");
    /** An active identity without tenants that accepts the invitation of tenant 45. */
    static final long OWNER_ID = 24L;
    /** The owner has changed the password three times: its tokens name a version that no other identity has. */
    static final long OWNER_TOKEN_VERSION = 4L;
    static final String OWNER_EMAIL = "owner@clinic.test";
    static final long NEW_TENANT_ID = 45L;
    static final String NEW_TENANT_CONTEXT = context("ctx-new-owner");
    static final String INVITATION_TOKEN = "invitation-token-0123456789abcdefghij";
    /** An invitation whose tenant another identity took over meanwhile. */
    static final String TAKEN_INVITATION_TOKEN = "invitation-token-taken-0123456789abc";
    /** An invitee still being set up, and the token of its setup link. */
    static final long INVITEE_ID = 25L;
    static final String INVITEE_EMAIL = "invitee@clinic.test";
    static final String SETUP_TOKEN = "setup-token-0123456789abcdefghijklmn";
    static final String INVITEE_INVITATION_TOKEN = "invitation-token-invitee-0123456789";
    /** A platform administrator without a tenant. */
    static final long ADMIN_ID = 26L;
    static final long ADMIN_TOKEN_VERSION = 2L;
    static final String ADMIN_EMAIL = "admin@example.test";
    /** The credential ID of the administrator's passkey, for logins that a test opens without using one. */
    static final String ADMIN_PASSKEY = "a-passkey-of-the-administrator";
    /** The random name that the administrator's passkeys are registered under. */
    static final String ADMIN_USER_HANDLE = "YWRtaW4tdXNlci1oYW5kbGU";

    private static String context(String seed) {
        return UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
    }

    @Bean
    InMemoryStateStore stateStore() {
        return new InMemoryStateStore();
    }

    @Bean
    SecretEncryptionCapability secretEncryption() {
        return new AesGcmEncryption();
    }

    @Bean
    SigningIssuer jwtIssuer() {
        return new SigningIssuer();
    }

    @Bean
    FakeIdentities identities() {
        return new FakeIdentities();
    }

    @Bean
    FakePasswords passwords() {
        return new FakePasswords();
    }

    @Bean
    FakeTenants tenants() {
        return new FakeTenants();
    }

    @Bean
    FakeBootstrap bootstrap() {
        return new FakeBootstrap();
    }

    @Bean
    HostExceptions hostExceptions() {
        return new HostExceptions();
    }

    /** Answers for all controllers, as a host does: what knows its status keeps it, anything else is a 500. */
    @RestControllerAdvice
    static final class HostExceptions {

        @ExceptionHandler(Exception.class)
        ResponseEntity<Map<String, Object>> answer(Exception failure) {
            int status = failure instanceof ErrorResponse known ? known.getStatusCode().value()
                    : failure instanceof HttpMessageNotReadableException ? 400
                    : failure instanceof InvalidParameterException wrong ? wrong.getErrorCode() : 500;
            return ResponseEntity.status(status).body(Map.of("code", "HOST-" + status));
        }
    }

    /** An installation whose first administrator is still to be created. */
    static final class FakeBootstrap implements BootstrapSessionCapability {

        static final String SETUP_CODE = "setup-code-0123456789abcdefghijklmn";
        /** What the Owner says to a code that is not the installation's, or to any while {@link #refusal} is set. */
        enum Refusal implements ErrorCode {
            WRONG_CODE(ErrorCategory.INVALID), OVER(ErrorCategory.CONFLICT), NO_ISSUER(ErrorCategory.UNAVAILABLE),
            LATE(ErrorCategory.DEADLINE_EXCEEDED);

            private final ErrorCategory category;

            Refusal(ErrorCategory category) {
                this.category = category;
            }

            @Override
            public String wireCode() {
                return "owner." + name().toLowerCase(Locale.ROOT);
            }

            @Override
            public ErrorCategory category() {
                return category;
            }
        }

        final AtomicInteger asked = new AtomicInteger();
        volatile Runnable beforeAnswer;
        volatile String clientIp;
        volatile Refusal refusal;
        volatile long lastsSeconds;
        /** The token of the session that was opened last. */
        volatile String token;

        FakeBootstrap() {
            clear();
        }

        void clear() {
            asked.set(0);
            beforeAnswer = () -> { };
            clientIp = null;
            refusal = null;
            lastsSeconds = 300;
            token = null;
        }

        @Override
        public BootstrapSession open(String setupCode, String clientIp) {
            int session = asked.incrementAndGet();
            this.clientIp = clientIp;
            beforeAnswer.run();
            Refusal says = refusal != null ? refusal : SETUP_CODE.equals(setupCode) ? null : Refusal.WRONG_CODE;
            if (says != null) {
                throw new BrixException(says, Map.of(), null) {
                };
            }
            token = "header." + Base64.getUrlEncoder().withoutPadding().encodeToString(
                    ("{\"bootstrap\":" + session + "}").getBytes(StandardCharsets.UTF_8)) + ".signature";
            return new BootstrapSession(token, lastsSeconds);
        }
    }

    /** State store with expiry, like the Redis adapter. */
    static final class InMemoryStateStore implements StateStoreCapability {

        private static final JsonMapper JSON = JsonMapper.builder().build();
        final Map<String, Entry> entries = new ConcurrentHashMap<>();
        /** The keys whose values the store does not take for now. */
        volatile Predicate<String> failing = key -> false;
        /** The keys whose values cannot be read for now. */
        volatile Predicate<String> unreadable = key -> false;
        /** Nothing can be read or written. */
        volatile boolean down;

        record Entry(String json, Instant expiresAt) {
        }

        @Override
        public <T> Optional<T> get(String key, Class<T> type) {
            answer(unreadable.test(key));
            Entry entry = entries.get(key);
            if (entry == null || (entry.expiresAt() != null && Instant.now().isAfter(entry.expiresAt()))) {
                entries.remove(key);
                return Optional.empty();
            }
            return Optional.of(JSON.readValue(entry.json(), type));
        }

        @Override
        public void put(String key, Object value) {
            answer(false);
            entries.put(key, new Entry(JSON.writeValueAsString(value), null));
        }

        @Override
        public void put(String key, Object value, Duration ttl) {
            answer(failing.test(key));
            entries.put(key, new Entry(JSON.writeValueAsString(value), Instant.now().plus(ttl)));
        }

        @Override
        public void remove(String key) {
            answer(false);
            entries.remove(key);
        }

        @Override
        public boolean exists(String key) {
            return get(key, Object.class).isPresent();
        }

        /** In one step, like Redis: of two that ask at the same time, one gets it. */
        @Override
        public <T> Optional<T> getAndRemove(String key, Class<T> type) {
            answer(failing.test(key));
            return Optional.ofNullable(entries.remove(key))
                    .filter(entry -> entry.expiresAt() == null || !Instant.now().isAfter(entry.expiresAt()))
                    .map(entry -> JSON.readValue(entry.json(), type));
        }

        @Override
        public boolean putIfAbsent(String key, Object value, Duration ttl) {
            answer(false);
            return entries.putIfAbsent(key, new Entry(JSON.writeValueAsString(value), Instant.now().plus(ttl))) == null;
        }

        private void answer(boolean refused) {
            if (down || refused) {
                throw new IllegalStateException("The store does not answer for now");
            }
        }

        /** Every stored value, as the store holds it. */
        String dump() {
            StringBuilder all = new StringBuilder();
            entries.forEach((key, entry) -> all.append(key).append('=').append(entry.json()).append('\n'));
            return all.toString();
        }
    }

    static final class AesGcmEncryption implements SecretEncryptionCapability {

        private final SecretKey key;
        private final SecureRandom random = new SecureRandom();

        AesGcmEncryption() {
            try {
                KeyGenerator generator = KeyGenerator.getInstance("AES");
                generator.init(256);
                key = generator.generateKey();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public String encryptSecret(String plaintextSecret) {
            try {
                byte[] iv = new byte[12];
                random.nextBytes(iv);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
                byte[] encrypted = cipher.doFinal(plaintextSecret.getBytes(StandardCharsets.UTF_8));
                return Base64.getEncoder().encodeToString(iv) + "." + Base64.getEncoder().encodeToString(encrypted);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public String decryptSecret(String encryptedSecret) {
            try {
                String[] parts = encryptedSecret.split("\\.");
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.getDecoder().decode(parts[0])));
                return new String(cipher.doFinal(Base64.getDecoder().decode(parts[1])), StandardCharsets.UTF_8);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Signs like the platform issuer: RS256 with a {@code kid}, actor claims plus the authentication event. */
    static final class SigningIssuer implements JwtIssuerCapability {

        final RSAKey key;
        /** What a platform token says that its holder may do, or {@code null} when it says nothing. */
        volatile List<String> platformPermissions = List.of("platform:tenant:read", "platform:audit:read");

        SigningIssuer() {
            try {
                key = new RSAKeyGenerator(2048).keyID("test-key").generate();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public IssuedToken issueActorAccessToken(ActorTokenRequest request, AuthenticationContext authentication) {
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", "brix-auth-center");
            claims.put("sub", String.valueOf(request.identityId()));
            claims.put("aud", AUDIENCE_ACTOR);
            claims.put("token_type", "access");
            claims.put("role", "actor");
            claims.put("scope", "actor");
            claims.put("tid", String.valueOf(request.tenantId()));
            claims.put("cid", request.contextId());
            claims.put("mid", String.valueOf(request.memberId()));
            claims.put("mtype", request.memberType());
            claims.put("mver", request.authzVersion());
            claims.put("tv", request.tokenVersion());
            putAuthentication(claims, authentication);
            return sign(claims);
        }

        @Override
        public IssuedToken issuePlatformAccessToken(PlatformAccessTokenRequest request,
                                                    AuthenticationContext authentication) {
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", "brix-auth-center");
            claims.put("sub", String.valueOf(request.identityId()));
            claims.put("aud", "brix-platform-api");
            claims.put("token_type", "access");
            claims.put("role", "platform-admin");
            claims.put("scope", "PLATFORM");
            claims.put("platform_role", request.platformRole());
            if (platformPermissions != null) {
                claims.put("permissions", platformPermissions);
            }
            claims.put("tv", request.tokenVersion());
            putAuthentication(claims, authentication);
            return sign(claims);
        }

        @Override
        public IssuedToken issueOidcIdToken(OidcIdTokenRequest request) {
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", request.issuer());
            claims.put("sub", request.subject());
            claims.put("aud", request.audience());
            claims.put("azp", request.audience());
            if (request.nonce() != null) {
                claims.put("nonce", request.nonce());
            }
            putAuthentication(claims, request.authentication());
            claims.putAll(request.additionalClaims());
            return sign(claims);
        }

        @Override
        public Map<String, Object> publicJwkSet() {
            return Map.of("keys", List.of(key.toPublicJWK().toJSONObject()));
        }

        private static void putAuthentication(Map<String, Object> claims, AuthenticationContext authentication) {
            claims.put("acr", authentication.acr());
            claims.put("amr", authentication.amr());
            claims.put("auth_time", authentication.authTime().getEpochSecond());
            claims.put("sid", authentication.sid());
        }

        private IssuedToken sign(Map<String, Object> claims) {
            try {
                Instant now = Instant.now();
                Instant expiresAt = now.plusSeconds(MAX_SESSION_ACCESS_TOKEN_SECONDS);
                JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder();
                claims.forEach(builder::claim);
                builder.issueTime(java.util.Date.from(now)).expirationTime(java.util.Date.from(expiresAt))
                        .jwtID(UUID.randomUUID().toString());
                SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                        .keyID(key.getKeyID()).type(JOSEObjectType.JWT).build(), builder.build());
                jwt.sign(new RSASSASigner(key));
                return new IssuedToken(jwt.serialize(), Instant.ofEpochSecond(now.getEpochSecond()),
                        Instant.ofEpochSecond(expiresAt.getEpochSecond()));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        /** Like the platform issuer: {@code aud=brix-identity} with the pre-context actions. */
        @Override
        public String issueIdentityToken(IdentityTokenRequest request) {
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("iss", "brix-auth-center");
            claims.put("sub", String.valueOf(request.identityId()));
            claims.put("aud", "brix-identity");
            claims.put("token_type", "identity");
            claims.put("scope", "identity");
            claims.put("email", request.email());
            claims.put("tv", request.tokenVersion());
            claims.put("allowed_actions", List.of("select_context", "register_tenant", "first_owner_accept"));
            return sign(claims).value();
        }

        @Override
        public String issueBootstrapSetupToken(BootstrapSetupTokenRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    /** One staff identity with a bound TOTP factor; each code works once. Tests set its status. */
    static final class FakeIdentities implements IdentityAccountCapability {

        final Set<String> usedCodes = ConcurrentHashMap.newKeySet();
        volatile String status = "ACTIVE";
        /** The Owner cannot read an identity for now, as when its database does not answer. */
        volatile boolean unavailable;
        /** Runs before a code is judged. */
        volatile Runnable beforeCode = () -> { };
        /** The FIRST_OWNER invitee being set up through the hosted setup page. */
        volatile String inviteeStatus = "PENDING_SETUP";
        volatile String inviteePasswordHash;
        volatile boolean inviteeHasNoTotp;
        volatile boolean inviteeEnrolled;
        /** The platform administrator's identity, and the identities with an active grant. */
        volatile String adminStatus = "ACTIVE";
        final Set<Long> administrators = ConcurrentHashMap.newKeySet();
        /** Whether the login of this identity at this time still counts, for one who is an administrator. */
        volatile BiPredicate<Long, Instant> loginStands = (identityId, authenticatedAt) -> true;
        /** The administrators' passkeys by their credential ID, in the order in which they came, and their names. */
        final Map<String, PlatformPasskeyRecord> passkeys = Collections.synchronizedMap(new LinkedHashMap<>(Map.of(
                ADMIN_PASSKEY,
                new PlatformPasskeyRecord(ADMIN_ID, ADMIN_USER_HANDLE, ADMIN_PASSKEY, "", List.of(), false))));
        final Map<String, String> labels = new ConcurrentHashMap<>();
        /** What the platform audit was given, and whether it takes anything for now. */
        final List<String> platformAudit = new CopyOnWriteArrayList<>();
        volatile boolean platformAuditFails;
        /** The setup links of the platform administrator that work, and the setups that were completed. */
        final Set<String> platformLinks = ConcurrentHashMap.newKeySet();
        final List<OperatorSetupRequest> operatorRequests = new CopyOnWriteArrayList<>();
        final List<PlatformSetupCompletion> platformSetups = new CopyOnWriteArrayList<>();
        /** The administrator's recovery codes, and the one that a link was asked for with. */
        final Set<String> recoveryCodes = ConcurrentHashMap.newKeySet();
        final Map<String, String> codesOfLinks = new ConcurrentHashMap<>();
        /** Runs after a setup was completed, for an answer that is lost. */
        volatile Runnable afterPlatformSetup = () -> { };
        volatile Runnable whileALinkIsAskedFor = () -> { };
        /** The trace that the log context had whenever a setup was opened, or an operator asked for a link. */
        final List<String> setupTraces = new CopyOnWriteArrayList<>();

        /** Whose email {@link #STAFF_EMAIL} is by now. */
        volatile long staffEmailOf = STAFF_ID;

        @Override
        public Optional<IdentityRecord> findIdentityByEmail(String email) {
            if (STAFF_EMAIL.equals(email)) {
                return findIdentityById(staffEmailOf);
            }
            if (OWNER_EMAIL.equals(email)) {
                return findIdentityById(OWNER_ID);
            }
            if (INVITEE_EMAIL.equals(email)) {
                return findIdentityById(INVITEE_ID);
            }
            return MULTI_EMAIL.equals(email) ? findIdentityById(MULTI_ID) : Optional.empty();
        }

        @Override
        public Optional<IdentityRecord> findIdentityById(Long id) {
            if (unavailable) {
                throw new IllegalStateException("The identity cannot be read for now");
            }
            if (Long.valueOf(STAFF_ID).equals(id)) {
                return Optional.of(new IdentityRecord(STAFF_ID, STAFF_EMAIL, "staff", "h:" + STAFF_PASSWORD,
                        status, false, 3L));
            }
            if (Long.valueOf(MULTI_ID).equals(id)) {
                return Optional.of(new IdentityRecord(MULTI_ID, MULTI_EMAIL, "multi", "h:" + STAFF_PASSWORD,
                        "ACTIVE", false, 1L));
            }
            if (Long.valueOf(OWNER_ID).equals(id)) {
                return Optional.of(new IdentityRecord(OWNER_ID, OWNER_EMAIL, "owner", "h:" + STAFF_PASSWORD,
                        "ACTIVE", false, OWNER_TOKEN_VERSION));
            }
            if (Long.valueOf(INVITEE_ID).equals(id)) {
                return Optional.of(new IdentityRecord(INVITEE_ID, INVITEE_EMAIL, "invitee", inviteePasswordHash,
                        inviteeStatus, false, 1L));
            }
            if (Long.valueOf(ADMIN_ID).equals(id)) {
                return Optional.of(new IdentityRecord(ADMIN_ID, ADMIN_EMAIL, "admin", null, adminStatus, false,
                        ADMIN_TOKEN_VERSION));
            }
            return Optional.empty();
        }

        @Override
        public boolean isTotpEnabled(Long identityId) {
            if (Long.valueOf(INVITEE_ID).equals(identityId)) {
                return "ACTIVE".equals(inviteeStatus) && !inviteeHasNoTotp;
            }
            return findIdentityById(identityId).isPresent();
        }

        @Override
        public Optional<CredentialSetupRecord> findCredentialSetup(String setupToken) {
            return setupToken.startsWith(SETUP_TOKEN) && "PENDING_SETUP".equals(inviteeStatus)
                    ? Optional.of(new CredentialSetupRecord(INVITEE_ID, INVITEE_EMAIL, "TENANT_FIRST_OWNER_SETUP",
                            Instant.now().plusSeconds(3600)))
                    : Optional.empty();
        }

        /** Like the identity Owner's policy, for the cases the tests use. */
        @Override
        public Optional<PasswordRejection> rejectNewPassword(Long identityId, String password) {
            if (password == null || password.codePointCount(0, password.length()) < 8) {
                return Optional.of(PasswordRejection.TOO_SHORT);
            }
            if ("password1".equalsIgnoreCase(password)) {
                return Optional.of(PasswordRejection.BREACHED);
            }
            return password.toLowerCase(java.util.Locale.ROOT).contains("invitee")
                    ? Optional.of(PasswordRejection.CONTAINS_ACCOUNT_NAME) : Optional.empty();
        }

        @Override
        public Optional<String> beginTotpEnrollment(String setupToken) {
            if (findCredentialSetup(setupToken).isEmpty()) {
                return Optional.empty();
            }
            inviteeEnrolled = true;
            return Optional.of("otpauth://totp/Brix:invitee%40clinic.test?secret=JBSWY3DPEHPK3PXP&issuer=Brix");
        }

        /** A code {@code 1xxxxx} of the enrolled secret completes the setup once. */
        @Override
        public CredentialSetupOutcome completeCredentialSetup(String setupToken, String passwordHash, String totpCode) {
            beforeCode.run();
            if (findCredentialSetup(setupToken).isEmpty()) {
                return CredentialSetupOutcome.INVALID_TOKEN;
            }
            if (!inviteeEnrolled || totpCode == null || !totpCode.matches("1\\d{5}") || !usedCodes.add(totpCode)) {
                return CredentialSetupOutcome.INVALID_CODE;
            }
            inviteePasswordHash = passwordHash;
            inviteeStatus = "ACTIVE";
            return CredentialSetupOutcome.COMPLETED;
        }

        /** Like the identity Owner, for an active identity only: any code {@code 1xxxxx} is valid once. */
        @Override
        public boolean verifyTotp(Long identityId, String code) {
            beforeCode.run();
            return findIdentityById(identityId).filter(identity -> "ACTIVE".equals(identity.status())).isPresent()
                    && code != null && code.matches("1\\d{5}") && usedCodes.add(code);
        }

        @Override
        public long getTokenVersion(Long identityId) {
            return 3L;
        }

        private void audit(String fact) {
            if (platformAuditFails) {
                throw new IllegalStateException("The platform audit takes nothing for now");
            }
            platformAudit.add(fact);
        }

        @Override
        public Optional<PlatformPasskeyRecord> findPlatformPasskey(String credentialId) {
            return Optional.ofNullable(passkeys.get(credentialId));
        }

        /** Like the identity Owner, without its rule for the counter: an active identity with an active grant. */
        @Override
        public boolean completePlatformPasskeyLogin(PlatformPasskeyUse use) {
            Long identityId = passkeys.get(use.credentialId()).identityId();
            boolean right = "ACTIVE".equals(adminStatus) && administrators.contains(identityId);
            audit((!right ? "refused by the Owner " : identityId.equals(use.signedInAs()) ? "confirmation " : "login ")
                    + use.credentialId() + " count=" + use.signatureCount()
                    + " backed-up=" + use.backedUp() + " " + use.clientIp());
            return right;
        }

        @Override
        public boolean platformLoginStands(Long identityId, Instant authenticatedAt) {
            if (unavailable) {
                throw new IllegalStateException("The identity cannot be read for now");
            }
            return "ACTIVE".equals(adminStatus) && administrators.contains(identityId)
                    && loginStands.test(identityId, authenticatedAt);
        }

        @Override
        public void recordPlatformLoginRefusal(String credentialId, PlatformLoginRefusal reason, String clientIp) {
            audit("refused " + credentialId + " " + reason + " " + clientIp);
        }

        @Override
        public void recordPlatformSessionEnd(Long identityId, PlatformSessionEnd reason, String clientIp) {
            audit("session-end " + identityId + " " + reason + " " + clientIp);
        }

        /** Like the identity Owner: the code is used up, and the link takes the place of those before. */
        @Override
        public boolean sendPlatformSetupLink(String email, String recoveryCode, String clientIp) {
            findIdentityById(ADMIN_ID);
            whileALinkIsAskedFor.run();
            boolean right = ADMIN_EMAIL.equals(email) && recoveryCodes.contains(recoveryCode);
            audit((right ? "link sent " : "link refused ") + clientIp);
            if (right) {
                String link = "link-" + UUID.randomUUID();
                recoveryCodes.remove(recoveryCode);
                platformLinks.clear();
                platformLinks.add(link);
                codesOfLinks.put(link, recoveryCode);
            }
            return right;
        }

        /** Like the identity Owner: an operator hears whether there is somebody to set up, and nothing of the link. */
        @Override
        public boolean sendPlatformSetupLink(OperatorSetupRequest request) {
            setupTraces.add(String.valueOf(MDC.get("traceId")));
            whileALinkIsAskedFor.run();
            findIdentityById(ADMIN_ID);
            if (!ADMIN_EMAIL.equals(request.email())) {
                return false;
            }
            operatorRequests.add(request);
            return true;
        }

        /** Like the identity Owner: a link works once, for an administrator with an active grant. */
        @Override
        public Optional<PlatformSetupRecord> openPlatformSetup(String setupToken, String recoveryCode,
                                                               String clientIp) {
            setupTraces.add(String.valueOf(MDC.get("traceId")));
            findIdentityById(ADMIN_ID);
            if (!platformLinks.contains(setupToken) || !administrators.contains(ADMIN_ID)) {
                audit("setup refused " + clientIp);
                return Optional.empty();
            }
            String asked = codesOfLinks.get(setupToken);
            boolean codeNeeded = asked != null && !asked.equals(recoveryCode);
            if (codeNeeded && recoveryCode != null) {
                audit("code refused " + clientIp);
            }
            return Optional.of(new PlatformSetupRecord(ADMIN_ID, ADMIN_EMAIL, ADMIN_USER_HANDLE,
                    "PENDING_SETUP".equals(adminStatus), codeNeeded));
        }

        @Override
        public List<String> newPlatformRecoveryCodes() {
            return IntStream.range(0, 10).mapToObj(i -> UUID.randomUUID().toString().replace("-", "").substring(0, 25)
                    .toUpperCase(Locale.ROOT).replaceAll("(.{5})(?=.)", "$1-")).toList();
        }

        @Override
        public PlatformSetupOutcome completePlatformSetup(PlatformSetupCompletion setup) {
            List<String> made = setup.passkeys().stream().map(NewPlatformPasskey::credentialId).toList();
            if (!platformLinks.contains(setup.setupToken()) && passkeys.keySet().containsAll(made)
                    && platformSetups.stream().anyMatch(done -> done.recoveryCodes().equals(setup.recoveryCodes()))) {
                return PlatformSetupOutcome.COMPLETED;
            }
            if (openPlatformSetup(setup.setupToken(), setup.usedRecoveryCode(), setup.clientIp())
                    .filter(opened -> !opened.recoveryCodeNeeded()).isEmpty()) {
                return PlatformSetupOutcome.INVALID_TOKEN;
            }
            if (made.stream().anyMatch(passkeys::containsKey)) {
                return PlatformSetupOutcome.PASSKEY_TAKEN;
            }
            audit("setup of " + setup.passkeys().stream().map(NewPlatformPasskey::label).toList() + " "
                    + setup.clientIp());
            platformLinks.remove(setup.setupToken());
            platformSetups.add(setup);
            passkeys.clear();
            setup.passkeys().forEach(passkey -> passkeys.put(passkey.credentialId(), new PlatformPasskeyRecord(ADMIN_ID,
                    ADMIN_USER_HANDLE, passkey.credentialId(), passkey.attestationObject(), passkey.transports(),
                    passkey.backupEligible())));
            setup.passkeys().forEach(passkey -> labels.put(passkey.credentialId(), passkey.label()));
            recoveryCodes.clear();
            recoveryCodes.addAll(setup.recoveryCodes());
            adminStatus = "ACTIVE";
            afterPlatformSetup.run();
            return PlatformSetupOutcome.COMPLETED;
        }

        private Optional<PlatformPasskeyRecord> verified(String credentialId) {
            findIdentityById(ADMIN_ID);
            return Optional.ofNullable(passkeys.get(credentialId)).filter(passkey -> "ACTIVE".equals(adminStatus)
                    && administrators.contains(passkey.identityId()));
        }

        @Override
        public Optional<PlatformAccountRecord> findPlatformAccount(String verifiedWith) {
            return verified(verifiedWith).map(own -> new PlatformAccountRecord(ADMIN_ID, ADMIN_EMAIL, own.userHandle(),
                    List.copyOf(passkeys.values()).stream().map(passkey -> new PlatformPasskeySummary(
                            passkey.credentialId(), labels.getOrDefault(passkey.credentialId(), "-"),
                            passkey.transports(), passkey.backupEligible(), Instant.parse("2026-12-01T09:00:00Z"),
                            null)).toList(), recoveryCodes.size(), Instant.parse("2026-12-01T09:00:00Z")));
        }

        /** Like the identity Owner: nothing changes without a passkey that still counts. */
        @Override
        public PlatformAccountOutcome addPlatformPasskey(String verifiedWith, NewPlatformPasskey passkey,
                                                         String clientIp) {
            Optional<PlatformPasskeyRecord> own = verified(verifiedWith);
            if (own.isEmpty()) {
                return PlatformAccountOutcome.NOT_VERIFIED;
            }
            if (passkeys.containsKey(passkey.credentialId())) {
                return PlatformAccountOutcome.PASSKEY_TAKEN;
            }
            if (passkeys.size() >= MAX_PLATFORM_PASSKEYS) {
                return PlatformAccountOutcome.TOO_MANY_PASSKEYS;
            }
            audit("added " + passkey.label() + " with " + verifiedWith + " " + clientIp);
            labels.put(passkey.credentialId(), passkey.label());
            passkeys.put(passkey.credentialId(), new PlatformPasskeyRecord(ADMIN_ID, own.get().userHandle(),
                    passkey.credentialId(), passkey.attestationObject(), passkey.transports(),
                    passkey.backupEligible()));
            return PlatformAccountOutcome.DONE;
        }

        @Override
        public PlatformAccountOutcome removePlatformPasskey(String verifiedWith, String credentialId,
                                                            String clientIp) {
            if (verified(verifiedWith).isEmpty()) {
                return PlatformAccountOutcome.NOT_VERIFIED;
            }
            if (passkeys.containsKey(credentialId)) {
                if (passkeys.size() == 1) {
                    return PlatformAccountOutcome.LAST_PASSKEY;
                }
                audit("removed " + credentialId + " with " + verifiedWith + " " + clientIp);
                passkeys.remove(credentialId);
            }
            return PlatformAccountOutcome.DONE;
        }

        @Override
        public PlatformAccountOutcome replacePlatformRecoveryCodes(String verifiedWith, List<String> newCodes,
                                                                   String clientIp) {
            if (verified(verifiedWith).isEmpty()) {
                return PlatformAccountOutcome.NOT_VERIFIED;
            }
            audit("codes replaced with " + verifiedWith + " " + clientIp);
            recoveryCodes.clear();
            recoveryCodes.addAll(newCodes);
            return PlatformAccountOutcome.DONE;
        }

        @Override
        public Optional<PlatformAdminRecord> findActivePlatformAdmin(Long identityId) {
            return administrators.contains(identityId)
                    ? Optional.of(new PlatformAdminRecord(5L, identityId, "PLATFORM_SUPER_ADMIN", false))
                    : Optional.empty();
        }
    }

    /** Hashes are {@code h:<password>}; counts every verification, known account or not. */
    static final class FakePasswords implements PasswordCapability {

        final AtomicInteger verifications = new AtomicInteger();
        /** Runs before a password is judged. */
        volatile Runnable beforeVerification = () -> { };

        @Override
        public String hash(String rawPassword) {
            return "h:" + rawPassword;
        }

        @Override
        public boolean verify(String rawPassword, String encodedPassword) {
            verifications.incrementAndGet();
            beforeVerification.run();
            return encodedPassword != null && encodedPassword.equals("h:" + rawPassword);
        }
    }

    /**
     * The staff identity is an active MEMBER of one tenant; the multi-tenant staff is a MEMBER of
     * tenant 42 and the OWNER of tenant 43; another person is a member of tenant 44. The owner
     * identity gets into tenant 45 when its invitation is accepted, as its OWNER or as a MEMBER.
     */
    static final class FakeTenants implements TenantAccessCapability {

        /** Switches the single-tenant staff membership off. */
        volatile boolean active = true;
        /** The contexts whose members are out of use, or their tenants. */
        final Set<String> outOfUse = ConcurrentHashMap.newKeySet();
        /** The role of that membership, and how often it has changed. */
        volatile String staffRole = "MEMBER";
        volatile long staffVersion = 3L;
        /** What an identity may enter cannot be read, or that somebody asked cannot be audited. */
        volatile boolean unavailable;
        /** Set by the tenant Owner's acceptance entry (the test API probe) once it accepted. */
        volatile boolean invitationAccepted;
        /** Whether the one whom tenant 45 invites is a member of tenant 42 already. */
        volatile boolean ownerElsewhere;
        /** What the invitation of tenant 45 is for. */
        volatile InvitationKind invitationKind = InvitationKind.FIRST_OWNER;
        /** Where each discovery said it comes from. */
        final List<DiscoveryContext> discoveries = new CopyOnWriteArrayList<>();
        /** The member and the tenant of each confirmation that is on record. */
        final List<String> reverified = new CopyOnWriteArrayList<>();

        TenantMembershipRecord membership() {
            return new TenantMembershipRecord(7L, TENANT_ID, "clinic", "Clinic", STAFF_ID, staffRole, "ACTIVE",
                    Instant.parse("2026-10-01T00:00:00Z"), CONTEXT_ID, staffVersion);
        }

        private List<TenantMembershipRecord> all() {
            Instant joined = Instant.parse("2026-10-01T00:00:00Z");
            List<TenantMembershipRecord> records = new java.util.ArrayList<>(List.of(
                    new TenantMembershipRecord(8L, TENANT_ID, "clinic", "Clinic", MULTI_ID, "MEMBER", "ACTIVE",
                            joined, MULTI_CONTEXT_A, 1L),
                    new TenantMembershipRecord(9L, OTHER_TENANT_ID, "hospital", "Hospital", MULTI_ID, "OWNER",
                            "ACTIVE", joined, MULTI_CONTEXT_B, 1L),
                    new TenantMembershipRecord(10L, 44L, "foreign", "Foreign", 23L, "OWNER", "ACTIVE", joined,
                            FOREIGN_CONTEXT, 1L)));
            if (active) {
                records.add(membership());
            }
            if (ownerElsewhere) {
                records.add(new TenantMembershipRecord(20L, TENANT_ID, "clinic", "Clinic", OWNER_ID, "MEMBER", "ACTIVE",
                        joined, OWNER_CONTEXT, 1L));
            }
            if (invitationAccepted) {
                records.add(new TenantMembershipRecord(11L, NEW_TENANT_ID, "new-clinic", "New Clinic", OWNER_ID,
                        invitationKind == InvitationKind.MEMBER ? "MEMBER" : "OWNER", "ACTIVE", Instant.now(),
                        NEW_TENANT_CONTEXT, 1L));
            }
            records.removeIf(record -> outOfUse.contains(record.contextId()));
            return records;
        }

        /** Pending invitations: tenant 45 for the owner, one already taken, one for the invitee. */
        @Override
        public Optional<PendingInvitationRecord> findPendingInvitation(String invitationToken) {
            if (INVITATION_TOKEN.equals(invitationToken) && !invitationAccepted) {
                return Optional.of(new PendingInvitationRecord(NEW_TENANT_ID, "New Clinic", OWNER_EMAIL, invitationKind));
            }
            if (TAKEN_INVITATION_TOKEN.equals(invitationToken)) {
                return Optional.of(new PendingInvitationRecord(47L, "Taken Clinic", OWNER_EMAIL,
                        InvitationKind.FIRST_OWNER));
            }
            if (invitationToken.startsWith(INVITEE_INVITATION_TOKEN)) {
                return Optional.of(new PendingInvitationRecord(46L, "Invitee Clinic", INVITEE_EMAIL,
                        InvitationKind.MEMBER));
            }
            return Optional.empty();
        }

        @Override
        public List<TenantMembershipRecord> getActiveMemberships(Long identityId, DiscoveryContext context) {
            // The runtime gives a discovery without its context no tenant (TenantAccessBoundary).
            discoveries.add(Objects.requireNonNull(context, "context must not be null"));
            answer();
            return all().stream().filter(m -> m.identityId().equals(identityId)).toList();
        }

        @Override
        public Optional<TenantMembershipRecord> findMembership(Long identityId, Long tenantId) {
            return all().stream()
                    .filter(m -> m.identityId().equals(identityId) && m.tenantId().equals(tenantId)).findFirst();
        }

        @Override
        public Optional<TenantMembershipRecord> recordReverification(Long identityId, Long tenantId) {
            answer();
            Optional<TenantMembershipRecord> member = findMembership(identityId, tenantId);
            member.ifPresent(found -> reverified.add(found.memberId() + " in " + tenantId));
            return member;
        }

        @Override
        public Optional<TenantMembershipRecord> findMembershipByContext(Long tenantId, String contextId) {
            answer();
            return all().stream()
                    .filter(m -> m.tenantId().equals(tenantId) && m.contextId().equals(contextId)).findFirst();
        }

        @Override
        public Optional<TenantPrincipalRecord> findPrincipalshipByContext(Long tenantId, String contextId) {
            return Optional.empty();
        }

        private void answer() {
            if (unavailable) {
                throw new IllegalStateException("The tenants do not answer for now");
            }
        }
    }
}
