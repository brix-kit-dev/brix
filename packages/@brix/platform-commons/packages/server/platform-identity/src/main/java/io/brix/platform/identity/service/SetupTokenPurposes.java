/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.service;

import java.util.Set;

/**
 * Stable setup-token purpose codes owned by platform-identity setup.
 */
final class SetupTokenPurposes {

    /** The first setup of a platform administrator. */
    static final String INITIAL_SETUP = "INITIAL_SETUP";
    /** A platform administrator sets up again with a recovery code (identity-auth BRX-IA-RECOVERY-001). */
    static final String RECOVERY_CODE = "RECOVERY_CODE";
    /** An operator lets a platform administrator set up again (identity-auth BRX-IA-RECOVERY-001). */
    static final String OPERATOR_RESET = "OPERATOR_RESET";
    /** Another platform administrator lets them set up again (identity-auth BRX-IA-RECOVERY-001). */
    static final String ADMINISTRATOR_RESET = "ADMINISTRATOR_RESET";
    /**
     * Somebody invited into a tenant sets up how they sign in. It has its name from the first owners, who were the only
     * ones; later members have it, too, so that an account has one such link that works, whoever has invited its owner.
     */
    static final String TENANT_FIRST_OWNER_SETUP = "TENANT_FIRST_OWNER_SETUP";

    /** Those that set up a platform administrator; one completed setup uses all links of its person up. */
    static final Set<String> PLATFORM = Set.of(INITIAL_SETUP, RECOVERY_CODE, OPERATOR_RESET, ADMINISTRATOR_RESET);

    private SetupTokenPurposes() {
    }
}
