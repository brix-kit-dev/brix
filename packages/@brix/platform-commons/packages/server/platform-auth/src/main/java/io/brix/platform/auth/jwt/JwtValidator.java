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
package io.brix.platform.auth.jwt;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.X509EncodedKeySpec;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import io.brix.platform.auth.context.AuthenticatedUser;
import io.brix.platform.auth.enums.TokenRole;
import io.brix.platform.auth.enums.TokenType;
import io.brix.platform.auth.exception.JwtConfigurationException;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import io.jsonwebtoken.UnsupportedJwtException;
import io.jsonwebtoken.io.AbstractDeserializer;
import io.jsonwebtoken.security.SignatureException;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.JwtIssuerCapability.AuthenticationContext;
import io.runtime.sdk.capability.TenantAccessCapability;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.TokenStreamFactory;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

/**
 * JWT Validator
 * <p>
 * Validates Token using RS256 public key, does not issue tokens
 * </p>
 *
 * @author Brix Platform Authors Platform Team
 * @version 1.0.0
 */
public class JwtValidator {

    private static final Logger logger = LoggerFactory.getLogger(JwtValidator.class);

    private final JwtProperties properties;
    private final PublicKey publicKey;
    /** Checks each token's {@code tv} against its identity's token version (A3). */
    private final IdentityAccountCapability identityAccountCapability;
    /** Checks each actor's and subject's context, and its authorization version (multi-tenant §8.2). */
    private final TenantAccessCapability tenantAccessCapability;

    /**
     * A validator checks every token with the identity and the tenant module, whose checks end a token before it
     * expires: a new password, a member or a principal disabled, a tenant out of use (multi-tenant §8.1 item 5).
     * Without either it is not built, so a host that verifies tokens without them does not start (convergence list
     * point 45m-2).
     *
     * @param properties JWT configuration
     * @param identityAccountCapability the identity module's token versions
     * @param tenantAccessCapability the tenant module's contexts and their authorization versions
     */
    public JwtValidator(
            JwtProperties properties,
            IdentityAccountCapability identityAccountCapability,
            TenantAccessCapability tenantAccessCapability) {
        this.identityAccountCapability = Objects.requireNonNull(identityAccountCapability,
                "a host that verifies tokens needs the identity module");
        this.tenantAccessCapability = Objects.requireNonNull(tenantAccessCapability,
                "a host that verifies tokens needs the tenant module");
        this.properties = properties;
        this.publicKey = loadPublicKey(properties.getPublicKeyPath());
    }

    /**
     * Validate Token and parse user information
     *
     * @param token JWT Token
     * @return Authenticated user information
     * @throws JwtValidationException Thrown when validation fails
     */
    public AuthenticatedUser validate(String token) throws JwtValidationException {
        // Remove Bearer prefix
        if (token != null && token.startsWith("Bearer ")) {
            token = token.substring(7);
        }
        if (token == null || token.isBlank()) {
            throw new JwtValidationException("Token is empty", JwtValidationException.Reason.EMPTY);
        }

        try {
            Claims claims = Jwts.parser()
                    .json(new TokenJson())
                    .verifyWith(publicKey)
                    .requireIssuer(properties.getIssuer())
                    .clockSkewSeconds(properties.getClockSkewSeconds())
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            return extractUser(claims);

        } catch (ExpiredJwtException e) {
            logger.debug("Token expired: {}", e.getMessage());
            throw new JwtValidationException("Token has expired", JwtValidationException.Reason.EXPIRED);
        } catch (SignatureException e) {
            // Only the kind of error, here and below: the library's messages repeat what the caller wrote.
            logger.warn("Invalid token signature: {}", e.getClass().getSimpleName());
            throw new JwtValidationException("Invalid token signature", JwtValidationException.Reason.INVALID_SIGNATURE);
        } catch (MalformedJwtException e) {
            logger.warn("Malformed token: {}", e.getClass().getSimpleName());
            throw new JwtValidationException("Malformed token", JwtValidationException.Reason.MALFORMED);
        } catch (UnsupportedJwtException e) {
            logger.warn("Unsupported token: {}", e.getClass().getSimpleName());
            throw new JwtValidationException("Unsupported token", JwtValidationException.Reason.UNSUPPORTED);
        } catch (JwtException e) {
            logger.warn("Token validation failed: {}", e.getClass().getSimpleName());
            throw new JwtValidationException("Token validation failed", JwtValidationException.Reason.INVALID);
        }
    }

    /**
     * Reads a token's JSON, its header before the signature is checked, as the host reads a request's: the platform's
     * JSON library, and no name kept for the next time. A name written twice makes it no token, nor is it one with
     * more after its JSON.
     */
    private static final class TokenJson extends AbstractDeserializer<Map<String, ?>> {

        private static final ObjectReader JSON = JsonMapper.builder(JsonFactory.builder()
                .disable(TokenStreamFactory.Feature.CANONICALIZE_PROPERTY_NAMES)
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build().readerForMapOf(Object.class);

        @Override
        protected Map<String, ?> doDeserialize(Reader json) {
            return JSON.readValue(json);
        }
    }

    /**
     * Extract user information from Claims.
     *
     * <p>Phase 2: Supports dual-track claim extraction (Actor/Subject).
     * Enforces mid/pid mutual exclusion constraint.
     *
     * @throws JwtValidationException if mid and pid are both present (constraint violation)
     */
    @SuppressWarnings("unchecked")
    private AuthenticatedUser extractUser(Claims claims) throws JwtValidationException {
        AuthenticatedUser user = new AuthenticatedUser();
        user.setUserId(claims.getSubject());
        // The contract names a token's tenant tid (multi-tenant §8), and nothing else (convergence list point 45m-3).
        user.setTenantId(claims.get("tid", String.class));
        user.setUsername(claims.get("username", String.class));
        user.setEmail(claims.get("email", String.class));
        user.setTokenVersion(claims.get("tv", Long.class));
        user.setJti(claims.get("jti", String.class));
        user.setScope(claims.get("scope", String.class));
        user.setAcr(claims.get("acr", String.class));
        user.setAuthTime(authTime(claims));

        Object permissionsObj = claims.get("permissions");
        if (permissionsObj instanceof List) {
            user.setPermissions((List<String>) permissionsObj);
        }

        // ===== Phase 2: 双轨 claim 解析 =====

        // Every bearer token the issuer signs names its type, and every one but the identity token its role: one
        // without them is refused, not read as an actor's access token (convergence list point 45m-1).
        user.setTokenType(tokenType(claims));
        user.setTokenRole(tokenRole(claims, user.getTokenType()));
        validateAudience(claims, user.getTokenType(), user.getTokenRole());
        boolean bootstrapSession = user.getTokenType() == TokenType.BOOTSTRAP_SETUP;
        if (bootstrapSession) {
            nameTheBootstrapSession(claims, user);
        } else if (user.getTokenRole() == TokenRole.PLATFORM_ADMIN) {
            requirePlatformLogin(claims);
        }

        // Actor claims (mid/mtype)
        String mid = claims.get("mid", String.class);
        String mtype = claims.get("mtype", String.class);

        // Subject claims (pid/ptype)
        String pid = claims.get("pid", String.class);
        String ptype = claims.get("ptype", String.class);

        // 安全红线 3.1: mid 与 pid 互斥硬约束
        if (mid != null && pid != null) {
            logger.warn("Token contains both mid and pid — mutual exclusion violation, sub={}",
                    claims.getSubject());
            throw new JwtValidationException(
                    "Token contains both mid and pid, which is not allowed",
                    JwtValidationException.Reason.INVALID);
        }

        user.setMemberId(mid);
        user.setMemberType(mtype);
        user.setPrincipalId(pid);
        user.setPrincipalType(ptype);

        // Identity Token: extract allowed_actions
        Object actionsObj = claims.get("allowed_actions");
        if (actionsObj instanceof List) {
            user.setAllowedActions((List<String>) actionsObj);
        }

        // A3: every token but the bootstrap session names its identity and that identity's token version, which a new
        // password raises. A bootstrap session has no identity behind it (super-admin 4.0.1 BRX-SA-BOOT-003): its
        // owner checks the session when it is used.
        if (!bootstrapSession) {
            validateTokenVersion(claims);
        }
        validateContextAuthzVersion(claims, user);

        return user;
    }

    /**
     * When the token's holder proved who they are. A token that does not say, or whose time is none, stays valid: where
     * an endpoint asks for a recent proof, the runtime asks its holder (root BRX-RS-SECURITY-015).
     */
    private static Instant authTime(Claims claims) {
        if (!(claims.get("auth_time") instanceof Number seconds)) {
            return null;
        }
        try {
            return Instant.ofEpochSecond(seconds.longValue());
        } catch (DateTimeException noTime) {
            return null;
        }
    }

    /**
     * The token names its identity by number and that identity's token version, and is no older than it (A3). A token
     * without them is refused, not let through unchecked (convergence list point 45m-2).
     */
    private void validateTokenVersion(Claims claims) throws JwtValidationException {
        String subjectId = claims.getSubject();
        Long tokenVersion = claims.get("tv", Long.class);
        long identityId;
        try {
            identityId = Long.parseLong(String.valueOf(subjectId));
        } catch (NumberFormatException e) {
            throw new JwtValidationException("Token names no identity", JwtValidationException.Reason.INVALID);
        }
        if (tokenVersion == null) {
            throw new JwtValidationException("Token names no token version", JwtValidationException.Reason.INVALID);
        }
        long currentVersion;
        try {
            currentVersion = identityAccountCapability.getTokenVersion(identityId);
        } catch (IllegalArgumentException e) {
            logger.warn("[A3] Identity not found during token-version check: sub={}", subjectId);
            throw new JwtValidationException("Identity not found", JwtValidationException.Reason.INVALID);
        }
        if (tokenVersion < currentVersion) {
            logger.warn("[A3] Token version stale: jwt.tv={}, db.tv={}, identityId={}",
                    tokenVersion, currentVersion, identityId);
            throw new JwtValidationException(
                    "Token has been invalidated (password was changed)",
                    JwtValidationException.Reason.INVALID);
        }
    }

    /** The token's type: a token that names none, or one the host does not know, is invalid. */
    private static TokenType tokenType(Claims claims) throws JwtValidationException {
        try {
            return TokenType.fromValue(claims.get("token_type", String.class));
        } catch (IllegalArgumentException e) {
            throw new JwtValidationException("Token names no type the host knows",
                    JwtValidationException.Reason.INVALID);
        }
    }

    /**
     * The token's role. An identity token names none, for it is for no tenant yet (multi-tenant §8), and one that names
     * a role is invalid. Every other token names a role the host knows.
     */
    private static TokenRole tokenRole(Claims claims, TokenType tokenType) throws JwtValidationException {
        String role = claims.get("role", String.class);
        if (tokenType == TokenType.IDENTITY) {
            if (role != null) {
                throw new JwtValidationException("An identity token names no role",
                        JwtValidationException.Reason.INVALID);
            }
            return null;
        }
        try {
            return TokenRole.fromValue(role);
        } catch (IllegalArgumentException e) {
            throw new JwtValidationException("Token names no role the host knows",
                    JwtValidationException.Reason.INVALID);
        }
    }

    /**
     * A bootstrap setup token's principal is its session, named by its {@code jti} (standard-link plan point 10b-7a,
     * D96): there is no bootstrap database identity (super-admin 4.0.1 BRX-SA-BOOT-003), so its {@code sub} names
     * none. The token carries only the bootstrap role and scope, and no tenant, member or principal.
     */
    private static void nameTheBootstrapSession(Claims claims, AuthenticatedUser user) throws JwtValidationException {
        String session = claims.getId();
        if (user.getTokenRole() != TokenRole.BOOTSTRAP
                || !"BOOTSTRAP".equals(claims.get("scope", String.class))
                || session == null || session.isBlank()
                || namesATenant(claims)) {
            throw new JwtValidationException("Bootstrap setup token is not a bootstrap session",
                    JwtValidationException.Reason.INVALID);
        }
        user.setUserId(session);
    }

    /**
     * A platform administrator's token is for no tenant (super-admin {@code BRX-SA-AUTH-001}): who administers the
     * platform and also works for a tenant signs in there. And it comes from a login with a passkey, whose key it names
     * (root S-19, super-admin {@code BRX-SA-AUTH-003}; RFC 8176). The platform signs no other. One that is not so was
     * signed by the version that still took a password, or the key was used elsewhere, or the issuer has a defect.
     */
    private static void requirePlatformLogin(Claims claims) throws JwtValidationException {
        if (namesATenant(claims)) {
            logger.warn("A platform administrator's token names a tenant, a member or a principal, sub={}",
                    claims.getSubject());
            throw new JwtValidationException("A platform administrator's token names no tenant, member or principal",
                    JwtValidationException.Reason.INVALID);
        }
        boolean namesItsKey = claims.get("amr") instanceof List<?> methods
                && (methods.contains("hwk") || methods.contains("swk"));
        if (!namesItsKey || !AuthenticationContext.PHISHING_RESISTANT.equals(claims.get("acr"))) {
            logger.warn("A platform administrator's token is not from a login with a passkey, sub={}",
                    claims.getSubject());
            throw new JwtValidationException("A platform administrator's token is from a login with a passkey",
                    JwtValidationException.Reason.INVALID);
        }
    }

    private static boolean namesATenant(Claims claims) {
        return claims.get("tid") != null || claims.get("mid") != null || claims.get("pid") != null;
    }

    private void validateAudience(Claims claims, TokenType tokenType, TokenRole tokenRole)
            throws JwtValidationException {
        String audience = readAudience(claims);
        if (tokenType == TokenType.IDENTITY) {
            requireAudience(audience, JwtIssuerCapability.AUDIENCE_IDENTITY, "Identity token audience mismatch");
            return;
        }
        if (tokenType == TokenType.ACCESS && tokenRole == TokenRole.ACTOR) {
            requireAudience(audience, JwtIssuerCapability.AUDIENCE_ACTOR, "Actor token audience mismatch");
            requireClaim(claims, "scope", "actor");
            return;
        }
        if (tokenType == TokenType.ACCESS && tokenRole == TokenRole.SUBJECT) {
            requireAudience(audience, JwtIssuerCapability.AUDIENCE_SUBJECT, "Subject token audience mismatch");
            requireClaim(claims, "scope", "subject");
            return;
        }
        if (!properties.getAudience().equals(audience)) {
            throw new JwtValidationException("Token audience mismatch", JwtValidationException.Reason.INVALID);
        }
    }

    /**
     * An actor's or a subject's access token names its context, by which the tenant owner finds the member or the
     * principal and checks it is still active, at the token's authorization version (multi-tenant §8.1 item 5, §8.2).
     * A token without its context is refused, not let through unchecked (convergence list point 45m-2).
     */
    private void validateContextAuthzVersion(Claims claims, AuthenticatedUser user)
            throws JwtValidationException {
        if (user.getTokenType() != TokenType.ACCESS) {
            return;
        }
        String contextId = claims.get("cid", String.class);
        if (contextId == null || contextId.isBlank()) {
            if (user.getTokenRole() == TokenRole.ACTOR || user.getTokenRole() == TokenRole.SUBJECT) {
                throw new JwtValidationException("Token names no context", JwtValidationException.Reason.INVALID);
            }
            return;
        }
        // The context is resolved inside the token's tenant (multi-tenant §6.4); a token whose
        // tenant does not own the context is stale.
        Long tenantId = tenantOf(user).orElseThrow(() -> staleAuthz("Context token carries no tenant"));
        if (user.getTokenRole() == TokenRole.ACTOR) {
            long mver = readLongClaim(claims, "mver");
            TenantAccessCapability.TenantMembershipRecord membership =
                    tenantAccessCapability.findMembershipByContext(tenantId, contextId)
                            .orElseThrow(() -> staleAuthz("Actor context is no longer active"));
            if (!String.valueOf(membership.identityId()).equals(user.getUserId())
                    || !String.valueOf(membership.memberId()).equals(user.getMemberId())
                    || mver != membership.authzVersion()) {
                throw staleAuthz("Actor authorization version is stale");
            }
        } else if (user.getTokenRole() == TokenRole.SUBJECT) {
            long pver = readLongClaim(claims, "pver");
            TenantAccessCapability.TenantPrincipalRecord principal =
                    tenantAccessCapability.findPrincipalshipByContext(tenantId, contextId)
                            .orElseThrow(() -> staleAuthz("Subject context is no longer active"));
            if (!String.valueOf(principal.identityId()).equals(user.getUserId())
                    || !String.valueOf(principal.principalId()).equals(user.getPrincipalId())
                    || pver != principal.authzVersion()) {
                throw staleAuthz("Subject authorization version is stale");
            }
        }
    }

    private static Optional<Long> tenantOf(AuthenticatedUser user) {
        String tenantId = user.getTenantId();
        if (tenantId == null || tenantId.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Long.valueOf(tenantId.trim()));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static String readAudience(Claims claims) {
        Object value = claims.get("aud");
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof Collection<?> values && !values.isEmpty()) {
            Object first = values.iterator().next();
            return first == null ? null : String.valueOf(first);
        }
        return null;
    }

    private static void requireAudience(String actual, String expected, String message)
            throws JwtValidationException {
        if (!expected.equals(actual)) {
            throw new JwtValidationException(message, JwtValidationException.Reason.INVALID);
        }
    }

    private static void requireClaim(Claims claims, String name, String expected)
            throws JwtValidationException {
        String actual = claims.get(name, String.class);
        if (!expected.equals(actual)) {
            throw new JwtValidationException("Token " + name + " mismatch", JwtValidationException.Reason.INVALID);
        }
    }

    private static long readLongClaim(Claims claims, String name) throws JwtValidationException {
        Object value = claims.get(name);
        if (value instanceof Number number) {
            return number.longValue();
        }
        throw new JwtValidationException("Missing " + name + " claim", JwtValidationException.Reason.INVALID);
    }

    private static JwtValidationException staleAuthz(String message) {
        return new JwtValidationException(message, JwtValidationException.Reason.REVOKED);
    }

    /**
     * Load RSA public key
     */
    private PublicKey loadPublicKey(String path) {
        try {
            ResourceLoader resourceLoader = new DefaultResourceLoader();
            Resource resource = resourceLoader.getResource(path);
            
            try (InputStream is = resource.getInputStream()) {
                String keyContent = new String(is.readAllBytes(), StandardCharsets.UTF_8);
                
                // Remove PEM header/footer and newlines
                keyContent = keyContent
                        .replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "")
                        .replaceAll("\\s", "");
                
                byte[] keyBytes = Base64.getDecoder().decode(keyContent);
                X509EncodedKeySpec spec = new X509EncodedKeySpec(keyBytes);
                KeyFactory keyFactory = KeyFactory.getInstance("RSA");
                
                return keyFactory.generatePublic(spec);
            }
        } catch (IOException e) {
            // [R10 Fix] Replace RuntimeException with domain-specific JwtConfigurationException
            // Public key loading failure must prevent application startup in insecure mode
            throw new JwtConfigurationException(
                "Failed to load JWT public key, authentication cannot be initialized", path, e);
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new JwtConfigurationException(
                "Failed to parse public key - invalid key format or unsupported algorithm", path, e);
        }
    }

    /**
     * JWT Validation Exception
     */
    public static class JwtValidationException extends Exception {
        
        public enum Reason {
            EMPTY, EXPIRED, INVALID_SIGNATURE, MALFORMED, UNSUPPORTED, INVALID, REVOKED
        }
        
        private final Reason reason;

        public JwtValidationException(String message, Reason reason) {
            super(message);
            this.reason = reason;
        }

        public Reason getReason() {
            return reason;
        }
    }
}
