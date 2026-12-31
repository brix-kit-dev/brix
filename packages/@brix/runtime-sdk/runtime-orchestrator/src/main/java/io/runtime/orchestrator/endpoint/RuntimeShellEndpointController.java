/*
 * Copyright 2026 Runtime SDK Authors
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
package io.runtime.orchestrator.endpoint;

import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;

import tools.jackson.databind.ObjectMapper;

import io.runtime.orchestrator.event.MessagePayloads;
import io.runtime.orchestrator.invocation.FatalErrors;
import io.runtime.sdk.capability.AuthCapability;
import io.runtime.sdk.capability.AuthenticatedPrincipal;
import io.runtime.sdk.error.ErrorCategory;

/**
 * Spring Web adapter for Runtime Shell plugin endpoints.
 *
 * <p>This controller is part of L2B Runtime. It owns only protocol adaptation:
 * HTTP data is converted to framework-neutral invocation data, dispatched
 * through the current immutable route snapshot, and translated back to a
 * protocol response.</p>
 *
 * <p>It reads no request body (root BRX-RS-MANIFEST-022, 3.4.0; standard-link
 * plan queue item 10, Q10b, D130): the body goes to the dispatcher unread, which
 * reads it only once the call has passed its access checks.</p>
 *
 * <p>Its answers are JSON, whatever the caller's {@code Accept} header says
 * (convergence list point 45k-2c), as the host's answers to what Spring refuses
 * are (D306): it answers once the handler has run and its writes have committed,
 * so the header never turns a call's answer into a 406.</p>
 *
 * @author Runtime SDK Team
 * @since 3.0.10
 */
@RestController
public class RuntimeShellEndpointController {

    private static final String ACTOR_HEADER = "x-actor-id";
    private static final String TENANT_HEADER = "x-tenant-id";
    private static final String TOKEN_ROLE_HEADER = "x-auth-token-role";
    private static final String TOKEN_TYPE_HEADER = "x-auth-token-type";
    private static final String TOKEN_SCOPE_HEADER = "x-auth-token-scope";
    private static final String PERMISSION_HEADER = "x-auth-permission";
    private static final String TENANT_ROLE_TYPE_HEADER = "x-auth-tenant-role-type";
    private static final String TENANT_REF_HEADER = "x-auth-tenant-ref-id";
    private static final String ALLOWED_ACTION_HEADER = "x-auth-allowed-action";
    private static final String ACR_HEADER = "x-auth-acr";
    private static final String AUTH_TIME_HEADER = "x-auth-time";
    /** Where the dispatcher reads {@link io.runtime.sdk.plugin.EndpointInvocation#callerAddress()} (point 45c-5). */
    private static final String CALLER_ADDRESS_HEADER = "x-caller-address";
    private static final String COOKIE_HEADER = "cookie";

    /** The body of a call whose query cannot be read: it fails as a body that is not JSON text does. */
    private static final EndpointRequestBody UNREADABLE_QUERY = longest -> {
        throw new EndpointRequestInvalidException(List.of(Map.of("path", "$", "rule", "query")));
    };

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(RuntimeShellEndpointController.class);

    private final PluginEndpointDispatcher dispatcher;
    private final ObjectProvider<AuthCapability> authCapabilityProvider;
    private final ObjectMapper json;

    /**
     * Creates the controller.
     *
     * @param dispatcher Runtime Shell endpoint dispatcher
     * @param authCapabilityProvider current request authentication context provider
     * @param json the host's mapper, which reads request bodies as the host's JSON converter would
     */
    public RuntimeShellEndpointController(
            PluginEndpointDispatcher dispatcher,
            ObjectProvider<AuthCapability> authCapabilityProvider,
            ObjectMapper json) {
        this.dispatcher = dispatcher;
        this.authCapabilityProvider = authCapabilityProvider;
        this.json = json;
    }

    /**
     * Dispatches HTTP requests to manifest-published plugin endpoints.
     *
     * @param request servlet request boundary object; its body goes to the dispatcher unread
     * @return protocol response
     * @throws HttpMediaTypeNotSupportedException when a call that passed its access checks has a body that is not
     *     JSON by its content type, which the host answers as it answers such a body (D132)
     */
    @RequestMapping(path = "/**", method = {
        RequestMethod.GET,
        RequestMethod.POST,
        RequestMethod.PUT,
        RequestMethod.PATCH,
        RequestMethod.DELETE
    })
    public ResponseEntity<Object> dispatch(HttpServletRequest request) throws HttpMediaTypeNotSupportedException {
        AtomicReference<String> traceId = new AtomicReference<>();
        // Root BRX-RS-MANIFEST-022 (3.4.0); standard-link plan queue item 10, Q10b, D130: the body is read by the
        // dispatcher, after the access checks, once, with every decimal digit (D123; convergence list point 45k-2b-2).
        EndpointRequestBody body = new ServletRequestBody(request, json);
        try {
            Map<String, List<String>> query = Map.of();
            try {
                query = queryParameters(request.getQueryString());
            } catch (IllegalArgumentException | CharacterCodingException unreadable) {
                // Such as "?a=%zz". The caller is told once the call has passed its access checks, as about a body
                // (standard-link plan §11.1, point 45i).
                log.debug("event=endpoint.query_unreadable method={} path={} cause={}", request.getMethod(),
                    requestPath(request), unreadable.getClass().getName());
                body = UNREADABLE_QUERY;
            }
            EndpointResponse answer = dispatcher.invoke(
                request.getMethod(),
                requestPath(request),
                body,
                query,
                trustedInvocationHeaders(headers(request), request.getRemoteAddr()),
                traceId::set);
            ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatusCode.valueOf(answer.status()));
            if (answer.replayed()) {
                response.header(EndpointReplay.REPLAYED_HEADER, "true");
            }
            // Root BRX-RS-MANIFEST-034: the text the runtime wrote, which the host's JSON settings do not change.
            return json(response, answer.body() == null ? null
                : MessagePayloads.write(answer.body()).getBytes(StandardCharsets.UTF_8));
        } catch (EndpointDispatchException e) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND, e.getMessage(), e);
        } catch (EndpointMediaTypeUnsupportedException e) {
            // Q10b, D132: answered as the host answers a body of a content type that it does not read.
            throw ServletRequestBody.unsupported(e);
        } catch (RuntimeException | Error e) {
            // An Error of a handler is answered here too. Spring MVC collects all the causes of one that it is to find
            // an answer for, and those of causes in a loop until the host has no memory left (point 2b of the 22).
            FatalErrors.rethrow(e);
            EndpointFailures.Failure failure = EndpointFailures.of(e);
            if (failure.unexpected()) {
                // Root BRX-RS-MANIFEST-022, ERROR-012: anything else is platform.unknown, with the cause in the log only.
                log.error("event=endpoint.failed method={} path={} traceId={}", request.getMethod(), requestPath(request),
                    traceId.get(), e);
            }
            return failure(failure, traceId.get());
        }
    }

    /**
     * Writes the error envelope: the code, the message, the violations of an invalid request, and the call's trace id
     * (root BRX-RS-ERROR-013). A caller who has to confirm first who they are is told so in the header, too (RFC 9470).
     */
    private static ResponseEntity<Object> failure(EndpointFailures.Failure failure, String traceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("errorCode", failure.code());
        body.put("message", failure.message());
        if (EndpointRequestInvalidException.CODE.equals(failure.code())) {
            // Standard-link plan L7.2: the paths and rules the request breaks, never its values.
            body.put("violations", failure.violations());
        }
        if (traceId != null) {
            body.put("traceId", traceId);
        }
        ResponseEntity.BodyBuilder answer = ResponseEntity.status(HttpStatusCode.valueOf(failure.status()));
        if (failure.challenge() != null) {
            answer.header(HttpHeaders.WWW_AUTHENTICATE, failure.challenge());
        }
        return json(answer, body);
    }

    /**
     * An answer in JSON, whatever the caller's {@code Accept} header says (convergence list point 45k-2c): with its
     * content type set, Spring writes the body as JSON and does not read the header. An answer without a body, such
     * as a {@code 204}, has no content type.
     *
     * <p>No answer is kept by a browser or by anything between it and the host: each is for this caller, and says what
     * is so now (super-admin BRX-SA-OWNER-006).</p>
     */
    private static ResponseEntity<Object> json(ResponseEntity.BodyBuilder answer, Object body) {
        answer.cacheControl(CacheControl.noStore());
        return body == null ? answer.build() : answer.contentType(MediaType.APPLICATION_JSON).body(body);
    }

    /** Returns the HTTP status of an error category. */
    static int status(ErrorCategory category) {
        return EndpointFailures.status(category);
    }

    private Map<String, List<String>> trustedInvocationHeaders(Map<String, List<String>> requestHeaders,
            String callerAddress) {
        Map<String, List<String>> result = new LinkedHashMap<>(requestHeaders);
        result.remove(ACTOR_HEADER);
        result.remove(TENANT_HEADER);
        result.remove(TOKEN_ROLE_HEADER);
        result.remove(TOKEN_TYPE_HEADER);
        result.remove(TOKEN_SCOPE_HEADER);
        result.remove(PERMISSION_HEADER);
        result.remove(TENANT_ROLE_TYPE_HEADER);
        result.remove(TENANT_REF_HEADER);
        result.remove(ALLOWED_ACTION_HEADER);
        result.remove(ACR_HEADER);
        result.remove(AUTH_TIME_HEADER);
        result.remove(CALLER_ADDRESS_HEADER);
        // Browser cookies carry the BFF session ID (root BRX-RS-SECURITY-012); handlers get the
        // verified principal instead and never see session credentials.
        result.remove(COOKIE_HEADER);

        nonBlank(callerAddress).ifPresent(address -> result.put(CALLER_ADDRESS_HEADER, List.of(address)));
        AuthCapability auth = authCapabilityProvider.getIfAvailable();
        authenticatedActorId(auth).ifPresent(actorId -> result.put(ACTOR_HEADER, List.of(actorId)));
        authenticatedTenantId(auth).ifPresent(tenantId -> result.put(TENANT_HEADER, List.of(tenantId)));
        Optional<AuthenticatedPrincipal> principal = authenticatedPrincipal(auth);
        principal.flatMap(RuntimeShellEndpointController::authenticatedTokenRole)
            .ifPresent(role -> result.put(TOKEN_ROLE_HEADER, List.of(role)));
        principal.flatMap(RuntimeShellEndpointController::authenticatedTokenType)
            .ifPresent(type -> result.put(TOKEN_TYPE_HEADER, List.of(type)));
        principal.flatMap(RuntimeShellEndpointController::authenticatedTokenScope)
            .ifPresent(scope -> result.put(TOKEN_SCOPE_HEADER, List.of(scope)));
        principal.map(AuthenticatedPrincipal::getPermissions)
            .filter(permissions -> !permissions.isEmpty())
            .ifPresent(permissions -> result.put(PERMISSION_HEADER, List.copyOf(permissions)));
        principal.flatMap(p -> nonBlank(p.getTenantRoleType()))
            .ifPresent(roleType -> result.put(TENANT_ROLE_TYPE_HEADER, List.of(roleType)));
        principal.flatMap(p -> nonBlank(p.getTenantRefId()))
            .ifPresent(refId -> result.put(TENANT_REF_HEADER, List.of(refId)));
        principal.map(AuthenticatedPrincipal::getAllowedActions)
            .filter(actions -> !actions.isEmpty())
            .ifPresent(actions -> result.put(ALLOWED_ACTION_HEADER, List.copyOf(actions)));
        principal.flatMap(p -> nonBlank(p.getAcr())).ifPresent(acr -> result.put(ACR_HEADER, List.of(acr)));
        principal.map(AuthenticatedPrincipal::getAuthTime)
            .ifPresent(at -> result.put(AUTH_TIME_HEADER, List.of(at.toString())));
        return Map.copyOf(result);
    }

    private static Optional<String> authenticatedActorId(AuthCapability auth) {
        if (auth == null || auth.getCurrentPrincipal() == null) {
            return Optional.empty();
        }
        String name = auth.getCurrentPrincipal().getName();
        return name == null || name.isBlank() ? Optional.empty() : Optional.of(name.trim());
    }

    private static Optional<String> authenticatedTenantId(AuthCapability auth) {
        if (auth == null) {
            return Optional.empty();
        }
        String tenantId = auth.getTenantId();
        return tenantId == null || tenantId.isBlank() ? Optional.empty() : Optional.of(tenantId.trim());
    }

    private static Optional<AuthenticatedPrincipal> authenticatedPrincipal(AuthCapability auth) {
        if (auth == null || !(auth.getCurrentPrincipal() instanceof AuthenticatedPrincipal principal)) {
            return Optional.empty();
        }
        return Optional.of(principal);
    }

    private static Optional<String> authenticatedTokenRole(AuthenticatedPrincipal principal) {
        String role = principal.getTokenRole();
        return role == null || role.isBlank() ? Optional.empty() : Optional.of(role.trim());
    }

    private static Optional<String> authenticatedTokenType(AuthenticatedPrincipal principal) {
        String type = principal.getTokenType();
        return type == null || type.isBlank() ? Optional.empty() : Optional.of(type.trim());
    }

    private static Optional<String> authenticatedTokenScope(AuthenticatedPrincipal principal) {
        String scope = principal.getTokenScope();
        return scope == null || scope.isBlank() ? Optional.empty() : Optional.of(scope.trim());
    }

    private static Optional<String> nonBlank(String value) {
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(value.trim());
    }

    private static String requestPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isBlank() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        return uri == null || uri.isBlank() ? "/" : uri;
    }

    /**
     * The parameters of the query, and of nothing else: the servlet container gives those of a form or an upload with
     * them, and would parse the body for that before the access checks (root BRX-RS-MANIFEST-022).
     *
     * @param query the query as it was sent, or {@code null}
     * @return the values by name, in the order they were sent; a name alone has the empty value
     * @throws IllegalArgumentException when a percent code is broken
     * @throws CharacterCodingException when the bytes are not UTF-8
     */
    private static Map<String, List<String>> queryParameters(String query) throws CharacterCodingException {
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> sent : UriComponentsBuilder.newInstance().query(query).build()
                .getQueryParams().entrySet()) {
            List<String> values = result.computeIfAbsent(decoded(sent.getKey()), name -> new ArrayList<>());
            for (String value : sent.getValue()) {
                values.add(value == null ? "" : decoded(value));
            }
        }
        return result;
    }

    /** Decodes a name or a value of the query, and fails where a decoder of the JDK or Spring would put a U+FFFD. */
    private static String decoded(String sent) throws CharacterCodingException {
        byte[] bytes = URLDecoder.decode(sent, StandardCharsets.ISO_8859_1).getBytes(StandardCharsets.ISO_8859_1);
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private static Map<String, List<String>> headers(HttpServletRequest request) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        Enumeration<String> names = request.getHeaderNames();
        while (names != null && names.hasMoreElements()) {
            String name = names.nextElement();
            List<String> values = new ArrayList<>();
            Enumeration<String> headerValues = request.getHeaders(name);
            while (headerValues != null && headerValues.hasMoreElements()) {
                values.add(headerValues.nextElement());
            }
            result.put(name.toLowerCase(Locale.ROOT), List.copyOf(values));
        }
        return result;
    }
}
