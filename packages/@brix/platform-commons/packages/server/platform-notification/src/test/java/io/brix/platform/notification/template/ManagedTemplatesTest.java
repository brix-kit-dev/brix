/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.notification.template;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import tools.jackson.databind.ObjectMapper;

import io.runtime.sdk.capability.NotificationTemplateKeys;

/** Every notification that the platform can send has its text, in both languages. */
class ManagedTemplatesTest {

    private final TemplateRepository templates =
            new TemplateRepository(new ObjectMapper(), getClass().getClassLoader());
    private final StrictTemplateRenderer renderer = new StrictTemplateRenderer();

    static Stream<String> keys() {
        return Arrays.stream(NotificationTemplateKeys.class.getFields()).map(key -> {
            try {
                return (String) key.get(null);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @ParameterizedTest
    @MethodSource("keys")
    void aTextSaysTheSameInBothLanguages(String key) {
        Set<String> variables = variables(key, "zh-CN");
        assertEquals(variables, variables(key, "en-US"));

        Map<String, String> values =
                variables.stream().collect(Collectors.toMap(Function.identity(), name -> "value of " + name));
        for (String locale : List.of("zh-CN", "en-US")) {
            String body = renderer.render(key, templates.load(key, locale), values).body();
            values.values().forEach(value -> assertTrue(body.contains(value), locale + " leaves out the " + value));
        }
    }

    /** What is known when a tenant's staff invites somebody, who has an account or has none yet. */
    @Test
    void theInvitationSaysWhoInvitesAndHowLongTheLinkWorks() {
        assertEquals(Set.of("inviteUrl", "tenantName", "days"),
                variables(NotificationTemplateKeys.TENANT_MEMBER_INVITATION, "zh-CN"));
        assertEquals(Set.of("setupUrl", "tenantName", "days"),
                variables(NotificationTemplateKeys.TENANT_MEMBER_SETUP, "zh-CN"));
    }

    /** What the identity Owner names when it tells an administrator something. */
    @Test
    void theNoticesTakeWhatTheirSenderKnows() {
        assertEquals(Set.of("setupUrl", "hours", "time"),
                variables(NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_INITIAL, "zh-CN"));
        assertEquals(Set.of("setupUrl", "hours", "time", "source"),
                variables(NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_RECOVERY, "zh-CN"));
        assertEquals(Set.of("setupUrl", "hours", "time", "operator"),
                variables(NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_OPERATOR, "zh-CN"));
        assertEquals(Set.of("setupUrl", "hours", "time", "administrator"),
                variables(NotificationTemplateKeys.PLATFORM_ADMIN_SETUP_ADMINISTRATOR, "zh-CN"));
        assertEquals(Set.of("time", "source", "passkey"),
                variables(NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_SIGNED_IN, "zh-CN"));
        assertEquals(Set.of("time"),
                variables(NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_SESSION_ENDED, "zh-CN"));
        assertEquals(Set.of("time"), variables(NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_REVOKED, "zh-CN"));
        assertEquals(Set.of("time", "newAdministrator", "addedBy"),
                variables(NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_ADMINISTRATOR_ADDED, "zh-CN"));
        assertEquals(Set.of("time", "source"),
                variables(NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_SETUP_COMPLETED, "zh-CN"));
        for (String change : List.of(NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_PASSKEY_ADDED,
                NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_PASSKEY_REMOVED)) {
            assertEquals(Set.of("time", "source", "passkey"), variables(change, "zh-CN"));
        }
        assertEquals(Set.of("time", "source"),
                variables(NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_RECOVERY_CODES_REPLACED, "zh-CN"));
    }

    /** Whoever gets it may revoke the one and reset the other. The new one has chosen the address that it shows. */
    @Test
    void theNoticeOfANewAdministratorSaysWhoIsWhoAndHasNoLink() {
        String key = NotificationTemplateKeys.PLATFORM_ADMIN_NOTICE_ADMINISTRATOR_ADDED;
        Map<String, String> values = Map.of("time", "2027-01-01 03:45 UTC", "newAdministrator", "new@example.test",
                "addedBy", "admin@example.test");
        Map.of("zh-CN", List.of("新的管理员：new@example.test\n添加人：admin@example.test\n", "重置 admin@example.test",
                        "不会在这封邮件里放链接"),
                "en-US", List.of("New administrator: new@example.test\nAdded by: admin@example.test\n",
                        "reset admin@example.test", "never puts a link in this email")).forEach((locale, said) -> {
                            String body = renderer.render(key, templates.load(key, locale), values).body();
                            said.forEach(words -> assertTrue(body.contains(words), locale + " does not say " + words));
                            assertFalse(body.contains("://") || body.contains("www."), locale);
                        });
    }

    private Set<String> variables(String key, String locale) {
        return new TreeSet<>(templates.load(key, locale).variables());
    }
}
