package io.infra.adapter.identity.provider;

import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.SessionCookieConfig;
import jakarta.servlet.SessionTrackingMode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.endpoint.web.annotation.WebEndpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.DelegatingFilterProxyRegistrationBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2Token;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;
import org.springframework.web.method.HandlerTypePredicate;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;

import io.infra.adapter.identity.provider.authorization.AuthorizationEntryPoint;
import io.infra.adapter.identity.provider.authorization.ClientPolicyValidator;
import io.infra.adapter.identity.provider.authorization.ClientSecretHash;
import io.infra.adapter.identity.provider.authorization.ConsoleClient;
import io.infra.adapter.identity.provider.authorization.ConsoleTokenGenerator;
import io.infra.adapter.identity.provider.authorization.HostedLoginSessionFilter;
import io.infra.adapter.identity.provider.authorization.StateStoreAuthorizationService;
import io.infra.adapter.identity.provider.bff.BffController;
import io.infra.adapter.identity.provider.bff.BffSessionRelayFilter;
import io.infra.adapter.identity.provider.bff.BffSessionStore;
import io.infra.adapter.identity.provider.bff.BffTokenClient;
import io.infra.adapter.identity.provider.bff.BootstrapBffController;
import io.infra.adapter.identity.provider.bff.BootstrapSessionStore;
import io.infra.adapter.identity.provider.bff.ConsoleBff;
import io.infra.adapter.identity.provider.bff.PlatformBffController;
import io.infra.adapter.identity.provider.login.DispatcherInvitationAcceptance;
import io.infra.adapter.identity.provider.login.HostedLoginController;
import io.infra.adapter.identity.provider.login.HostedLoginPages;
import io.infra.adapter.identity.provider.login.HostedSetupController;
import io.infra.adapter.identity.provider.login.InvitationAcceptance;
import io.infra.adapter.identity.provider.login.PlatformAccountController;
import io.infra.adapter.identity.provider.login.PlatformLoginController;
import io.infra.adapter.identity.provider.login.PlatformRecoveryController;
import io.infra.adapter.identity.provider.login.PlatformSetupController;
import io.infra.adapter.identity.provider.management.PlatformSetupEndpoint;
import io.infra.adapter.identity.provider.support.ContextSwitchIntents;
import io.infra.adapter.identity.provider.support.ControllerOutages;
import io.infra.adapter.identity.provider.support.EncryptedStateStore;
import io.infra.adapter.identity.provider.support.LoginSessionRevocations;
import io.infra.adapter.identity.provider.support.OutageFilter;
import io.infra.adapter.identity.provider.support.ProtocolRateLimitFilter;
import io.infra.adapter.identity.provider.support.RequestTraceFilter;
import io.infra.adapter.identity.provider.support.Secrets;
import io.runtime.sdk.capability.BootstrapSessionCapability;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.JwtIssuerCapability;
import io.runtime.sdk.capability.PasswordCapability;
import io.runtime.sdk.capability.SecretEncryptionCapability;
import io.runtime.sdk.capability.StateStoreCapability;
import io.runtime.sdk.capability.TenantAccessCapability;
import tools.jackson.databind.json.JsonMapper;

/**
 * Assembles the identity protocol surface (root {@code BRX-RS-SECURITY-011}, identity-auth
 * 1.0 §2): the embedded Spring Authorization Server with the consoles as its clients
 * ({@link ConsoleClient}), the hosted login API and pages, and the consoles' BFF.
 *
 * <p>It only runs when the Host Composition selects it ({@code brix.identity-provider.enabled}).
 * Its Spring Security filter chains only see the reserved prefixes {@code /oauth2/**},
 * {@code /.well-known/**}, {@code /auth/**} and {@code /bff/**}; {@code /api/**} stays with the
 * Dispatcher, which only gains the BFF session relay in front of its authentication step.
 * Identity, credential and tenant data are read through Layer 2A contracts only
 * ({@code BRX-IA-LAYER-001}).</p>
 *
 * @since 3.2.0
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "brix.identity-provider", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(IdentityProviderProperties.class)
@EnableWebSecurity
public class IdentityProviderAutoConfiguration {

    /** Login session cookie of the identity protocol surface. */
    public static final String LOGIN_SESSION_COOKIE = "__Host-brix-idp";

    static final String[] RESERVED_PREFIXES = {"/oauth2/*", "/.well-known/*", "/auth/*", "/bff/*"};
    static final String PROTOCOL_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; font-src 'self'; connect-src 'self'; frame-ancestors 'none'; "
            + "form-action 'self'; base-uri 'none'; object-src 'none'";

    private static final Logger log = LoggerFactory.getLogger(IdentityProviderAutoConfiguration.class);
    /** As the host of a URL: four numbers, or an IPv6 address in brackets. */
    private static final Pattern IP_ADDRESS = Pattern.compile("[0-9.]+|\\[.*]");
    /** The origins where a browser has passkeys: those with https, and the machine that it runs on. */
    private static final Pattern SECURE = Pattern.compile("https://|http://([^/:]+\\.)?localhost(:\\d+)?$");
    private static final Clock CLOCK = Clock.systemUTC();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ClientSecretHash CLIENT_SECRETS = new ClientSecretHash();

    @Bean
    ConsoleSecrets identityProviderConsoleSecrets(IdentityProviderProperties properties) {
        return new ConsoleSecrets(Map.of(
                ConsoleClient.TENANT, configuredOrRandom(properties.getTenantConsole().getClientSecret()),
                ConsoleClient.PLATFORM, configuredOrRandom(properties.getPlatformConsole().getClientSecret())));
    }

    private static String configuredOrRandom(String secret) {
        return secret == null || secret.isBlank() ? Secrets.randomToken(32) : secret;
    }

    @Bean
    EncryptedStateStore identityProviderStateStore(StateStoreCapability stateStore,
                                                   SecretEncryptionCapability encryption) {
        return new EncryptedStateStore(stateStore, encryption, JSON);
    }

    @Bean
    RegisteredClientRepository identityProviderClients(IdentityProviderProperties properties, ConsoleSecrets secrets) {
        String issuer = properties.requireIssuerOrigin();
        return new InMemoryRegisteredClientRepository(
                registration(ConsoleClient.TENANT, issuer, secrets, properties.getSession().requireAbsoluteTimeout()),
                registration(ConsoleClient.PLATFORM, issuer, secrets,
                        properties.getPlatformConsole().requireAbsoluteTimeout()));
    }

    private static RegisteredClient registration(ConsoleClient console, String issuer, ConsoleSecrets secrets,
                                                 Duration longestSession) {
        return RegisteredClient.withId(console.clientId())
                .clientId(console.clientId())
                .clientSecret(CLIENT_SECRETS.encode(secrets.of(console)))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri(issuer + console.callbackPath())
                .scope(OidcScopes.OPENID)
                .scope(OidcScopes.PROFILE)
                .scope(OidcScopes.EMAIL)
                .clientSettings(ClientSettings.builder()
                        .requireProofKey(true)
                        .requireAuthorizationConsent(false)
                        .build())
                .tokenSettings(TokenSettings.builder()
                        .authorizationCodeTimeToLive(Duration.ofMinutes(2))
                        .accessTokenTimeToLive(Duration.ofSeconds(JwtIssuerCapability.MAX_SESSION_ACCESS_TOKEN_SECONDS))
                        .accessTokenFormat(OAuth2TokenFormat.SELF_CONTAINED)
                        .refreshTokenTimeToLive(longestSession)
                        .reuseRefreshTokens(false)
                        .idTokenSignatureAlgorithm(SignatureAlgorithm.RS256)
                        .build())
                .build();
    }

    @Bean
    LoginSessionRevocations identityProviderLoginSessionRevocations(EncryptedStateStore store,
                                                                    IdentityProviderProperties properties) {
        Duration staff = properties.getSession().requireAbsoluteTimeout();
        Duration platform = properties.getPlatformConsole().requireAbsoluteTimeout();
        return new LoginSessionRevocations(store, staff.compareTo(platform) > 0 ? staff : platform);
    }

    @Bean
    ContextSwitchIntents identityProviderContextSwitchIntents(EncryptedStateStore store) {
        return new ContextSwitchIntents(store);
    }

    @Bean
    OAuth2AuthorizationService identityProviderAuthorizations(EncryptedStateStore store,
                                                              RegisteredClientRepository clients,
                                                              LoginSessionRevocations revocations,
                                                              IdentityAccountCapability identities) {
        return new StateStoreAuthorizationService(store, clients, revocations, identities);
    }

    @Bean
    JWKSource<SecurityContext> identityProviderJwkSource(JwtIssuerCapability issuer) {
        try {
            JWKSet keys = JWKSet.parse(issuer.publicJwkSet());
            if (keys.getKeys().isEmpty() || keys.getKeys().stream().anyMatch(key -> key.isPrivate())) {
                throw new IllegalStateException("The JWT issuer must publish public signing keys only");
            }
            return new ImmutableJWKSet<>(keys);
        } catch (ParseException e) {
            throw new IllegalStateException("The JWT issuer published an invalid JWK Set", e);
        }
    }

    /**
     * Authenticates access tokens at the OpenID Connect userinfo endpoint: the signature and
     * lifetime here, and the authorization server additionally requires an active authorization
     * record for the token.
     */
    @Bean
    JwtDecoder identityProviderUserInfoDecoder(JWKSource<SecurityContext> jwkSource) {
        return NimbusJwtDecoder.withJwkSource(jwkSource).build();
    }

    @Bean
    OAuth2TokenGenerator<OAuth2Token> identityProviderTokenGenerator(JwtIssuerCapability issuer,
                                                                    IdentityAccountCapability identities,
                                                                    TenantAccessCapability tenants,
                                                                    LoginSessionRevocations revocations,
                                                                    IdentityProviderProperties properties) {
        return new ConsoleTokenGenerator(issuer, identities, tenants, revocations, properties.requireIssuerOrigin(),
                JSON, properties.getPlatformConsole().requireAbsoluteTimeout(), CLOCK);
    }

    @Bean
    AuthorizationServerSettings identityProviderServerSettings(IdentityProviderProperties properties) {
        // Every endpoint stays under the reserved prefixes (identity-auth BRX-IA-LAYER-003).
        return AuthorizationServerSettings.builder()
                .issuer(properties.requireIssuerOrigin())
                .oidcUserInfoEndpoint("/oauth2/userinfo")
                .oidcLogoutEndpoint("/oauth2/logout")
                .oidcClientRegistrationEndpoint("/oauth2/oidc-register")
                .build();
    }

    @Bean
    SessionRegistry identityProviderSessionRegistry() {
        return new SessionRegistryImpl();
    }

    /** Removes ended login sessions from the session registry the authorization server keeps. */
    @Bean
    ServletListenerRegistrationBean<HttpSessionEventPublisher> identityProviderSessionEvents() {
        return new ServletListenerRegistrationBean<>(new HttpSessionEventPublisher());
    }

    /**
     * Holds the shared request limit of both chains. It is deliberately not a {@code Filter}
     * bean: Spring Boot would also register such a bean for every path, {@code /api/**} included.
     */
    @Bean
    ProtocolLimits identityProviderRateLimit(IdentityProviderProperties properties,
                                             ConsoleSecrets secrets,
                                             LoginSessionRevocations revocations,
                                             ContextSwitchIntents switchIntents,
                                             TenantAccessCapability tenants) {
        return new ProtocolLimits(
                new ProtocolRateLimitFilter(properties.getLogin().getMaxRequestsPerSourcePerMinute(),
                        Arrays.stream(ConsoleClient.values())
                                .map(console -> Secrets.basicAuthorization(console.clientId(), secrets.of(console)))
                                .toList()),
                new HostedLoginSessionFilter(revocations, switchIntents, tenants,
                        properties.getSession().requireAbsoluteTimeout(), CLOCK));
    }

    @Bean
    @Order(1)
    SecurityFilterChain identityAuthorizationServerChain(HttpSecurity http,
                                                         IdentityProviderProperties properties,
                                                         RegisteredClientRepository clients,
                                                         OAuth2AuthorizationService authorizations,
                                                         OAuth2TokenGenerator<OAuth2Token> tokens,
                                                         AuthorizationServerSettings settings,
                                                         ProtocolLimits limits) throws Exception {
        OAuth2AuthorizationServerConfigurer authorizationServer = new OAuth2AuthorizationServerConfigurer();
        ClientPolicyValidator clientPolicy = new ClientPolicyValidator();
        http.securityMatcher(authorizationServer.getEndpointsMatcher())
                .with(authorizationServer, server -> server
                        .registeredClientRepository(clients)
                        .authorizationService(authorizations)
                        .tokenGenerator(tokens)
                        .authorizationServerSettings(settings)
                        .clientAuthentication(client -> client.authenticationProviders(CLIENT_SECRETS.install()))
                        .authorizationEndpoint(endpoint -> endpoint.authenticationProviders(clientPolicy.install()))
                        .oidc(Customizer.withDefaults()))
                .authorizeHttpRequests(authorize -> authorize.anyRequest().authenticated())
                .exceptionHandling(exceptions -> exceptions.defaultAuthenticationEntryPointFor(
                        new AuthorizationEntryPoint(loginPage(ConsoleClient.TENANT, properties),
                                loginPage(ConsoleClient.PLATFORM, properties),
                                properties.getLogin().getTransactionTimeout()),
                        new MediaTypeRequestMatcher(MediaType.TEXT_HTML)))
                // It would open a session for every caller; the entry point lets the browser keep the query.
                .requestCache(AbstractHttpConfigurer::disable)
                .headers(IdentityProviderAutoConfiguration::protocolHeaders)
                .addFilterBefore(limits.filter(), SecurityContextHolderFilter.class)
                .addFilterAfter(limits.loginSession(), SecurityContextHolderFilter.class);
        return http.build();
    }

    private static AuthenticationEntryPoint loginPage(ConsoleClient console, IdentityProviderProperties properties) {
        return new LoginUrlAuthenticationEntryPoint(properties.requireIssuerOrigin() + console.loginPath());
    }

    @Bean
    @Order(2)
    SecurityFilterChain identityProtocolSurfaceChain(HttpSecurity http, ProtocolLimits limits) throws Exception {
        http.securityMatcher("/auth/**", "/bff/**", "/oauth2/**", "/.well-known/**")
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers("/auth/**", "/bff/**").permitAll()
                        .anyRequest().denyAll())
                // The BFF checks its own per-session CSRF token. The hosted login's is in a cookie of its own:
                // it is needed before the caller has a session.
                .csrf(csrf -> csrf
                        .csrfTokenRepository(hostedLoginCsrfTokens())
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers("/bff/**"))
                .headers(IdentityProviderAutoConfiguration::protocolHeaders)
                .requestCache(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .addFilterBefore(limits.filter(), SecurityContextHolderFilter.class)
                .addFilterAfter(limits.loginSession(), SecurityContextHolderFilter.class);
        return http.build();
    }

    /** Around the security chains, so that what is recorded there has the request's trace too. */
    @Bean
    FilterRegistrationBean<RequestTraceFilter> identityProviderRequestTraces() {
        FilterRegistrationBean<RequestTraceFilter> registration =
                new FilterRegistrationBean<>(new RequestTraceFilter());
        registration.addUrlPatterns(RESERVED_PREFIXES);
        registration.setOrder(-102);
        registration.setName("identityProviderRequestTraceFilter");
        return registration;
    }

    /** Around everything that answers, and inside the trace, which its log line then has. */
    @Bean
    FilterRegistrationBean<OutageFilter> identityProviderOutages(IdentityProviderProperties properties) {
        String issuer = properties.requireIssuerOrigin();
        FilterRegistrationBean<OutageFilter> registration = new FilterRegistrationBean<>(new OutageFilter(request ->
                ConsoleClient.soughtBy(request.getServletPath(), request.getParameter("client_id"))
                        .map(console -> issuer + console.errorPath()).orElse(null)));
        registration.addUrlPatterns(RESERVED_PREFIXES);
        registration.setOrder(-101);
        registration.setName("identityProviderOutageFilter");
        return registration;
    }

    /** The host's own handler of exceptions would answer the failures of this adapter's controllers before the filter. */
    @Bean
    ControllerOutages identityProviderControllerOutages() {
        return new ControllerOutages(HandlerTypePredicate.forBasePackageClass(IdentityProviderAutoConfiguration.class));
    }

    /** The security chains only run for the reserved prefixes, never for {@code /api/**}. */
    @Bean
    DelegatingFilterProxyRegistrationBean identityProtocolSecurityFilter() {
        DelegatingFilterProxyRegistrationBean registration =
                new DelegatingFilterProxyRegistrationBean("springSecurityFilterChain");
        registration.addUrlPatterns(RESERVED_PREFIXES);
        registration.setDispatcherTypes(EnumSet.of(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR));
        registration.setOrder(-100);
        return registration;
    }

    /**
     * The login session of the identity protocol surface: a {@code __Host-} cookie, sent on
     * top-level navigations to the authorization endpoint ({@code SameSite=Lax}); never in URLs.
     */
    @Bean
    ServletContextInitializer identityProviderLoginSessionCookie() {
        return servletContext -> {
            servletContext.setSessionTrackingModes(Set.of(SessionTrackingMode.COOKIE));
            SessionCookieConfig cookie = servletContext.getSessionCookieConfig();
            cookie.setName(LOGIN_SESSION_COOKIE);
            cookie.setHttpOnly(true);
            cookie.setSecure(true);
            cookie.setPath("/");
            cookie.setAttribute("SameSite", "Lax");
        };
    }

    /** Accepts invitations through the tenant Owner's own entry, over the loopback interface. */
    @Bean
    InvitationAcceptance identityProviderInvitationAcceptance(JwtIssuerCapability issuer,
                                                             IdentityProviderProperties properties,
                                                             Environment environment) {
        return new DispatcherInvitationAcceptance(issuer, internalBaseUrl(properties, environment),
                properties.getTenantConsole().getFirstOwnerAcceptPath());
    }

    @Bean
    HostedLoginController identityProviderHostedLogin(IdentityAccountCapability identities,
                                                      PasswordCapability passwords,
                                                      TenantAccessCapability tenants,
                                                      InvitationAcceptance invitations,
                                                      IdentityProviderProperties properties,
                                                      EncryptedStateStore store,
                                                      LoginSessionRevocations revocations, ConsoleBffs bffs) {
        return new HostedLoginController(identities, passwords, tenants, invitations, properties, store,
                revocations, bffs.tenant(), CLOCK);
    }

    @Bean
    PlatformLoginController identityProviderPlatformLogin(IdentityAccountCapability identities, ConsoleBffs bffs,
                                                          EncryptedStateStore store,
                                                          IdentityProviderProperties properties) {
        String issuer = properties.requireIssuerOrigin();
        String rpId = properties.getPlatformConsole().requireRpId(issuer);
        if (IP_ADDRESS.matcher(rpId).matches() || !SECURE.matcher(issuer).lookingAt()) {
            log.warn("[IdentityProvider] no browser uses a passkey at {}, so platform administrators cannot sign in: "
                    + "brix.identity-provider.issuer needs https and a domain name", issuer);
        }
        return new PlatformLoginController(identities, bffs.platform(), store, issuer, rpId,
                properties.getLogin().requireThrottleWindow(), CLOCK);
    }

    @Bean
    PlatformRecoveryController identityProviderPlatformRecovery(IdentityAccountCapability identities,
                                                                IdentityProviderProperties properties) {
        return new PlatformRecoveryController(identities, properties.getLogin().requireThrottleWindow(), CLOCK);
    }

    @Bean
    PlatformSetupController identityProviderPlatformSetup(IdentityAccountCapability identities,
                                                          IdentityProviderProperties properties) {
        String issuer = properties.requireIssuerOrigin();
        return new PlatformSetupController(identities, issuer, properties.getPlatformConsole().requireRpId(issuer),
                properties.getLogin().getSetupTimeout(), properties.getLogin().requireThrottleWindow(), CLOCK);
    }

    @Bean
    PlatformAccountController identityProviderPlatformAccount(IdentityAccountCapability identities,
                                                              IdentityProviderProperties properties) {
        String issuer = properties.requireIssuerOrigin();
        return new PlatformAccountController(identities, issuer, properties.getPlatformConsole().requireRpId(issuer),
                properties.getPlatformConsole().getAppPath(), properties.getLogin().getSetupTimeout(), CLOCK);
    }

    /** What an operator can do for platform administrators, on a host that has actuator. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(WebEndpoint.class)
    static class Management {

        @Bean
        PlatformSetupEndpoint identityProviderPlatformSetupEndpoint(IdentityAccountCapability identities) {
            return new PlatformSetupEndpoint(identities);
        }
    }

    @Bean
    HostedSetupController identityProviderHostedSetup(IdentityAccountCapability identities,
                                                      PasswordCapability passwords,
                                                      IdentityProviderProperties properties) {
        return new HostedSetupController(identities, passwords, properties, CLOCK);
    }

    @Bean
    HostedLoginPages identityProviderHostedLoginPages() {
        return new HostedLoginPages();
    }

    @Bean
    ShortBodies identityProviderShortBodies() {
        return new ShortBodies();
    }

    @Bean
    ConsoleBffs identityProviderConsoleBffs(IdentityProviderProperties properties, ConsoleSecrets secrets,
                                            EncryptedStateStore store, LoginSessionRevocations revocations,
                                            IdentityAccountCapability identities,
                                            JWKSource<SecurityContext> jwkSource, Environment environment) {
        String issuer = properties.requireIssuerOrigin();
        Supplier<String> ownUrl = internalBaseUrl(properties, environment);
        // Half of the threads that answer requests, for both consoles together. A host that sets no number has 200.
        int threads = environment.getProperty("server.tomcat.threads.max", Integer.class, 200);
        Semaphore asking = new Semaphore(Math.max(1, threads / 2));
        IdentityProviderProperties.PlatformConsole platform = properties.getPlatformConsole();
        return new ConsoleBffs(
                new ConsoleBff(ConsoleClient.TENANT, issuer, properties.getTenantConsole().getAppPath(),
                        properties.getSession().requireAbsoluteTimeout(),
                        new BffSessionStore(store, "bff:", properties.getSession().requireIdleTimeout(), revocations,
                                CLOCK),
                        new BffTokenClient(issuer, ConsoleClient.TENANT, secrets.of(ConsoleClient.TENANT), ownUrl,
                                jwkSource, asking),
                        revocations, session -> true, CLOCK),
                new ConsoleBff(ConsoleClient.PLATFORM, issuer, platform.getAppPath(), platform.requireAbsoluteTimeout(),
                        new BffSessionStore(store, "bff:platform:", platform.requireIdleTimeout(), revocations, CLOCK),
                        new BffTokenClient(issuer, ConsoleClient.PLATFORM, secrets.of(ConsoleClient.PLATFORM), ownUrl,
                                jwkSource, asking),
                        revocations, session -> identities.platformLoginStands(Long.valueOf(session.subject()),
                                Instant.ofEpochSecond(session.authTime())), CLOCK));
    }

    @Bean
    BffController identityProviderBff(ConsoleBffs bffs, TenantAccessCapability tenants,
                                      ContextSwitchIntents switchIntents, IdentityProviderProperties properties) {
        return new BffController(bffs.tenant(), tenants, switchIntents, properties.getTenantConsole().getContextPath());
    }

    @Bean
    PlatformBffController identityProviderPlatformBff(ConsoleBffs bffs, IdentityAccountCapability identities) {
        return new PlatformBffController(bffs.platform(), identities);
    }

    @Bean
    BootstrapSessionStore identityProviderBootstrapSessions(EncryptedStateStore store) {
        return new BootstrapSessionStore(store);
    }

    @Bean
    BootstrapBffController identityProviderBootstrapBff(BootstrapSessionCapability bootstrap,
                                                        BootstrapSessionStore sessions,
                                                        IdentityProviderProperties properties) {
        return new BootstrapBffController(bootstrap, sessions, properties.requireBrowserOrigin(),
                properties.getLogin().requireThrottleWindow(), CLOCK);
    }

    /** Runs before the Dispatcher's authentication step ({@code SecurityContextFilter}, order -100). */
    @Bean
    FilterRegistrationBean<BffSessionRelayFilter> identityProviderBffRelay(ConsoleBffs bffs,
                                                                           BootstrapSessionStore bootstrap) {
        FilterRegistrationBean<BffSessionRelayFilter> registration =
                new FilterRegistrationBean<>(new BffSessionRelayFilter(bffs.tenant(), bffs.platform(), bootstrap));
        registration.addUrlPatterns("/api/*");
        registration.setOrder(-110);
        registration.setName("bffSessionRelayFilter");
        return registration;
    }

    /** The page gets the token in an answer and sends it back in a header, which no other site can. */
    private static CookieCsrfTokenRepository hostedLoginCsrfTokens() {
        CookieCsrfTokenRepository tokens = new CookieCsrfTokenRepository();
        tokens.setCookieName("__Host-brix-idp-csrf");
        tokens.setCookiePath("/");
        tokens.setHeaderName("X-CSRF-TOKEN");
        tokens.setCookieCustomizer(cookie -> cookie.secure(true).sameSite("Strict"));
        return tokens;
    }

    static void protocolHeaders(HeadersConfigurer<HttpSecurity> headers) {
        headers.contentSecurityPolicy(csp -> csp.policyDirectives(PROTOCOL_POLICY))
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                .frameOptions(HeadersConfigurer.FrameOptionsConfig::deny);
    }

    private static Supplier<String> internalBaseUrl(IdentityProviderProperties properties, Environment environment) {
        return () -> {
            String configured = properties.getInternalBaseUrl();
            if (configured != null && !configured.isBlank()) {
                return configured.endsWith("/") ? configured.substring(0, configured.length() - 1) : configured;
            }
            String port = environment.getProperty("local.server.port", environment.getProperty("server.port", "8080"));
            return "http://127.0.0.1:" + port;
        };
    }

    /**
     * Filters shared by both chains. They are deliberately not {@code Filter} beans: Spring Boot
     * would also register such beans for every path, {@code /api/**} included.
     */
    record ProtocolLimits(ProtocolRateLimitFilter filter, HostedLoginSessionFilter loginSession) {
    }

    /** Each console's BFF, with a client, cookies and sessions of its own. */
    record ConsoleBffs(ConsoleBff tenant, ConsoleBff platform) {
    }

    /** The consoles' client secrets, shared by the authorization server and the BFF. */
    record ConsoleSecrets(Map<ConsoleClient, String> secrets) {

        String of(ConsoleClient console) {
            return secrets.get(console);
        }

        @Override
        public String toString() {
            return "ConsoleSecrets{of=" + secrets.keySet() + "}";
        }
    }
}
