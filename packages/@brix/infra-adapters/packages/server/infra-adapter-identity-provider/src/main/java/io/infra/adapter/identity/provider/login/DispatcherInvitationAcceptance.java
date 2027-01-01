package io.infra.adapter.identity.provider.login;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import io.infra.adapter.identity.provider.support.Secrets;
import io.runtime.sdk.capability.IdentityAccountCapability.IdentityRecord;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.JwtIssuerCapability.IdentityTokenRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls the tenant Owner's acceptance entry, one for first owners and later members, through the Dispatcher of this process,
 * over the loopback interface like the BFF's other API calls, so the entry's own authentication,
 * tenant-context and acceptance rules decide.
 *
 * <p>The call authenticates with an Identity Token ({@code aud=brix-identity}, action
 * {@code first_owner_accept}) issued for the identity that has just completed both factors. It is
 * used once here and never reaches the browser (identity-auth {@code BRX-IA-SESSION-003}, root
 * S-20).</p>
 *
 * <p>The entry replays its answer ({@code BRX-TENANT-ENTRY-005}; standard-link plan point 10b-1), so
 * the key is the same each time an invitation is accepted: the hash of its token, which the
 * runtime may keep where the token itself must not go (identity-auth {@code BRX-IA-ONBOARD-003}).</p>
 *
 * @since 3.2.0
 */
public final class DispatcherInvitationAcceptance implements InvitationAcceptance {

    private static final Logger log = LoggerFactory.getLogger(DispatcherInvitationAcceptance.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** What every code of the tenant Owner begins with. */
    private static final String TENANT_OWNER = "platform-tenant.";
    /** The tenant Owner's codes the page tells apart (standard-link queue item 39, 39c, D263). */
    private static final String TENANT_NOT_PENDING = "platform-tenant.tenant_not_pending_activation";
    private static final String OWNER_EXISTS = "platform-tenant.first_owner_already_exists";
    private static final String EMAIL_MISMATCH = "platform-tenant.first_owner_invitation_email_mismatch";
    /** The account administers the platform (super-admin {@code BRX-SA-TENANT-002}). */
    private static final String NOT_ELIGIBLE = "platform-tenant.first_owner_invitee_identity_not_eligible";
    /** No tenant slot is left (39g, D269): the tenant Owner answered 500 here before. */
    private static final String QUOTA_EXCEEDED = "platform-tenant.installation_quota_exceeded";
    private static final String ALREADY_MEMBER = "platform-tenant.already_member";
    private static final String TENANT_NOT_IN_USE = "platform-tenant.tenant_not_in_use";

    private final JwtIssuerCapability issuer;
    private final Supplier<String> internalBaseUrl;
    private final String path;
    private final RestClient client;

    public DispatcherInvitationAcceptance(JwtIssuerCapability issuer, Supplier<String> internalBaseUrl, String path) {
        this.issuer = Objects.requireNonNull(issuer, "issuer must not be null");
        this.internalBaseUrl = Objects.requireNonNull(internalBaseUrl, "internalBaseUrl must not be null");
        this.path = Objects.requireNonNull(path, "path must not be null");
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(2));
        requestFactory.setReadTimeout(Duration.ofSeconds(15));
        this.client = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Override
    public Outcome accept(IdentityRecord identity, String invitationToken) {
        String identityToken = issuer.issueIdentityToken(
                new IdentityTokenRequest(identity.id(), identity.email(), identity.username(), identity.tokenVersion()));
        try {
            Map<String, Object> accepted = client.post()
                    .uri(internalBaseUrl.get() + path)
                    .headers(headers -> {
                        headers.setBearerAuth(identityToken);
                        headers.set("Idempotency-Key", Secrets.sha256(invitationToken));
                    })
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(Map.of("invitationToken", invitationToken))
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() {});
            Object tenantId = accepted == null ? null : accepted.get("tenantId");
            return tenantId == null ? Outcome.refused("unavailable") : Outcome.accepted(Long.valueOf(String.valueOf(tenantId)));
        } catch (RestClientResponseException e) {
            String code = errorCode(e.getResponseBodyAsString());
            log.info("Invitation acceptance refused: status={} code={}", e.getStatusCode().value(), code);
            return Outcome.refused(reason(e.getStatusCode().value(), code));
        } catch (RuntimeException e) {
            log.warn("Invitation acceptance unavailable: {}", e.getClass().getSimpleName());
            return Outcome.refused("unavailable");
        }
    }

    /**
     * The page's stable reason for an answer. Only the tenant Owner knows that an invitation is no good. Any other
     * refusal says nothing against it, such as the runtime's while the same acceptance is still running.
     */
    static String reason(int status, String code) {
        if (status >= 500 || code == null || !code.startsWith(TENANT_OWNER)) {
            return "unavailable";
        }
        return switch (code) {
            case QUOTA_EXCEEDED -> "invitation_quota";
            case TENANT_NOT_PENDING, OWNER_EXISTS -> "invitation_taken";
            case EMAIL_MISMATCH -> "invitation_mismatch";
            case NOT_ELIGIBLE -> HostedLoginController.INVITATION_NOT_ELIGIBLE;
            case ALREADY_MEMBER -> "invitation_already_member";
            case TENANT_NOT_IN_USE -> "invitation_tenant_closed";
            default -> "invitation_invalid";
        };
    }

    private static String errorCode(String body) {
        try {
            JsonNode node = JSON.readTree(body);
            JsonNode code = node == null ? null : node.get("errorCode");
            return code == null || !code.isString() ? null : code.asString();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
