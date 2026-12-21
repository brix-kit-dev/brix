/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.auth.servlet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

import io.brix.platform.auth.jwt.JwtValidator;
import io.runtime.sdk.capability.AuthCapability;
import io.runtime.sdk.capability.IdentityAccountCapability;
import io.runtime.sdk.capability.TenantAccessCapability;

class SecurityServletAutoConfigurationTest {

    @Test
    void registersSecurityContextFilterWithJwtValidatorInServletRuntime(@TempDir Path tempDir) throws Exception {
        TestKeys keys = writeKeys(tempDir);

        withTheIdentityAndTenantModules(runner(keys)).run(context -> {
                    assertThat(context).hasSingleBean(JwtValidator.class);
                    assertThat(context).hasSingleBean(AuthCapability.class);
                    assertThat(context).hasBean("securityContextFilter");
                    assertThat(context.getBean("securityContextFilter"))
                            .isInstanceOf(FilterRegistrationBean.class);
                });
    }

    /**
     * The configuration finds out who the caller is and authorizes nothing: the Runtime Dispatcher authorizes each entry
     * by the permission IDs it declares (super-admin §4.1). An aspect or exception advice added here would be a second
     * authorization path nothing declares, as {@code PermissionAspect} was until standard-link plan queue item 18 (18d,
     * D159), so the beans it defines are pinned.
     */
    @Test
    void definesOnlyTheCallersContextAndAuthorizesNothing(@TempDir Path tempDir) throws Exception {
        TestKeys keys = writeKeys(tempDir);
        withTheIdentityAndTenantModules(runner(keys)).run(context -> {
                    ConfigurableListableBeanFactory factory = context.getBeanFactory();
                    String configuration = SecurityServletAutoConfiguration.class.getName();
                    assertThat(Arrays.stream(factory.getBeanDefinitionNames())
                            .filter(name -> configuration.equals(factory.getBeanDefinition(name).getFactoryBeanName())))
                            .containsExactlyInAnyOrder(
                                    "securityContextHolder",
                                    "jwtValidator",
                                    "simpleAuthContextCapability",
                                    "securityContextFilter");
                });
    }

    /**
     * Convergence list point 45m-2 (finding N12 of 45i's review): a host that verified tokens without the identity or
     * the tenant module skipped, without a word, the checks that end a token before it expires. It does not start.
     */
    @Test
    void aHostWithoutTheIdentityOrTheTenantModuleDoesNotStart(@TempDir Path tempDir) throws Exception {
        TestKeys keys = writeKeys(tempDir);
        runner(keys)
                .withBean(TenantAccessCapability.class, () -> mock(TenantAccessCapability.class))
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining(IdentityAccountCapability.class.getName()));
        runner(keys)
                .withBean(IdentityAccountCapability.class, () -> mock(IdentityAccountCapability.class))
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining(TenantAccessCapability.class.getName()));
    }

    /** Only a host that verifies tokens needs the two modules: one that verifies none starts without them. */
    @Test
    void aHostThatVerifiesNoTokensStartsWithoutTheIdentityAndTenantModules(@TempDir Path tempDir) throws Exception {
        runner(writeKeys(tempDir))
                .withPropertyValues("platform.security.jwt.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(JwtValidator.class);
                    assertThat(context).doesNotHaveBean("securityContextFilter");
                });
    }

    private static WebApplicationContextRunner runner(TestKeys keys) {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(SecurityServletAutoConfiguration.class))
                .withPropertyValues(
                        "platform.security.jwt.private-key-path=" + keys.privateKeyPath().toUri(),
                        "platform.security.jwt.public-key-path=" + keys.publicKeyPath().toUri());
    }

    private static WebApplicationContextRunner withTheIdentityAndTenantModules(WebApplicationContextRunner runner) {
        return runner
                .withBean(IdentityAccountCapability.class, () -> mock(IdentityAccountCapability.class))
                .withBean(TenantAccessCapability.class, () -> mock(TenantAccessCapability.class));
    }

    private static TestKeys writeKeys(Path tempDir) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();

        Path privateKeyPath = tempDir.resolve("jwt-private.pem");
        Files.writeString(
                privateKeyPath,
                // Only the PEM header: the test generates the key when it runs.
                "-----BEGIN PRIVATE KEY-----\n" // gitleaks:allow
                        + Base64.getMimeEncoder(64, new byte[] {'\n'})
                                .encodeToString(keyPair.getPrivate().getEncoded())
                        + "\n-----END PRIVATE KEY-----\n",
                StandardCharsets.US_ASCII);

        Path publicKeyPath = tempDir.resolve("jwt-public.pem");
        Files.writeString(
                publicKeyPath,
                "-----BEGIN PUBLIC KEY-----\n"
                        + Base64.getMimeEncoder(64, new byte[] {'\n'})
                                .encodeToString(keyPair.getPublic().getEncoded())
                        + "\n-----END PUBLIC KEY-----\n",
                StandardCharsets.US_ASCII);

        return new TestKeys(privateKeyPath, publicKeyPath);
    }

    private record TestKeys(Path privateKeyPath, Path publicKeyPath) {
    }
}
