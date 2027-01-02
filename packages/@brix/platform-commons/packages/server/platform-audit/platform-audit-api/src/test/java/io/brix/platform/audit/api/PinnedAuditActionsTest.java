/*
 * Copyright 2026 Brix Authors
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
package io.brix.platform.audit.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Published audit action ids never change and are never reused (super-admin §5), pinned the way platform-auth-api pins the
 * role and permission ids (standard-link plan D118).
 *
 * <p>The ids live in the audit rows, in the identity facts on their way to the audit and in the console's filter, and javac
 * copies each constant into the code that uses it, so a changed value loses sight of the old rows without a compile error.
 * Adding an id means adding it here in the same change, where review sees it; changing or removing one fails.</p>
 */
class PinnedAuditActionsTest {

    @Test
    void theActionsOwnersRecordArePinned() {
        assertThat(PlatformAuditActions.OWNER_RECORDED).containsExactlyInAnyOrder(
            "SUPER_ADMIN_LOGIN_SUCCESS",
            "SUPER_ADMIN_LOGIN_FAILED",
            "SUPER_ADMIN_REVERIFIED",
            "SUPER_ADMIN_LOGOUT",
            "SUPER_ADMIN_CREATED",
            "SUPER_ADMIN_REVOKED",
            "SUPER_ADMIN_PASSWORD_RESET",
            "SUPER_ADMIN_PASSWORD_CHANGED",
            "BOOTSTRAP_SESSION_OPENED",
            "BOOTSTRAP_ADMIN_CREATED",
            "BOOTSTRAP_ADMIN_DEACTIVATED",
            "BOOTSTRAP_CLOSED",
            "SETUP_TOKEN_ISSUED",
            "SETUP_TOKEN_USED",
            "SETUP_TOKEN_INVALID",
            "IDENTITY_PASSWORD_SET",
            "TOTP_BOUND",
            "PASSKEY_REGISTERED",
            "PASSKEY_REMOVED",
            "RECOVERY_CODES_GENERATED",
            "RECOVERY_CODE_USED",
            "IDENTITY_ACTIVATED",
            "IDENTITY_DISABLED",
            "IDENTITY_LOCKED",
            "TENANT_CREATED",
            "TENANT_STATUS_CHANGED",
            "FIRST_OWNER_INVITATION_CREATED",
            "FIRST_OWNER_INVITATION_RESENT",
            "FIRST_OWNER_INVITATION_REVOKED",
            "TENANTS_VIEWED",
            "FIRST_OWNER_INVITATION_VIEWED",
            "MESSAGES_VIEWED",
            "MESSAGE_PAYLOAD_VIEWED");
    }

    /** Only the runtime writes these: an action that left this set could be written through the internal contract. */
    @Test
    void theRuntimesPolicyUsesArePinned() {
        assertThat(PlatformAuditActions.POLICY_USES).containsExactlyInAnyOrder(
            "LOGIN_TENANT_DISCOVERY",
            "FIRST_OWNER_INVITEE_SETUP_FANOUT");
    }

    /** A constant in neither set compiles, and the audit refuses it only when somebody writes the first one. */
    @Test
    void everyConstantIsNamedLikeItsIdAndBelongsToASet() throws IllegalAccessException {
        List<String> ids = new ArrayList<>();
        for (Field field : PlatformAuditActions.class.getDeclaredFields()) {
            if (field.isSynthetic() || field.getType() != String.class) {
                continue; // a coverage agent's own field; the sets
            }
            int modifiers = field.getModifiers();
            assertThat(Modifier.isPublic(modifiers) && Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers))
                .as("%s is a public static final String", field.getName()).isTrue();
            assertThat(field.get(null)).isEqualTo(field.getName());
            ids.add(field.getName());
        }
        assertThat(ids).containsExactlyInAnyOrderElementsOf(PlatformAuditActions.ALL);
    }
}
