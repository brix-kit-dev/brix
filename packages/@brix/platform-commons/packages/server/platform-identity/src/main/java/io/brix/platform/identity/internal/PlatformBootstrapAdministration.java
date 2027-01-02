/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity.internal;

import java.util.List;

/**
 * Internal contract for Bootstrap Stage A administration.
 *
 * <p>Consumers may only access this contract through Runtime Shell internal
 * contract resolution. The contract exposes stable DTOs and commands only; it
 * never exposes repositories, entities, transactions, setup codes, or raw setup
 * tokens. The session that the first administrator is created in is opened at the
 * identity protocol surface, through {@link io.runtime.sdk.capability.BootstrapSessionCapability}.</p>
 */
public interface PlatformBootstrapAdministration {

    /** Stable contract identifier declared in Runtime descriptors. */
    String CONTRACT_ID = "brix.internal.platform.bootstrap-administration";

    /**
     * Contract version. 2.0.0 (standard-link plan point 10b-7a, D99): {@link CreateFirstPlatformAdminCommand} names the
     * runtime-verified bootstrap session instead of carrying its raw token. 3.0.0 (Major, standard-link queue item 39,
     * 39g, D269): every refusal is a {@link PlatformBootstrapAdministrationException} whose code declares its category
     * and is named {@code platform-identity.<reason>}; they were {@code IllegalArgumentException}s and
     * {@code IllegalStateException}s. 4.0.0 (Major, RFC-013): the contract opens no session any more.
     * 4.1.0: the codes know a setup code whose time is over, and no administrator is created once the bootstrap was
     * switched off.
     */
    String CONTRACT_VERSION = "4.1.0";

    /** What a bootstrap session may do, and so what its token carries (super-admin {@code BRX-SA-BOOT-004}). */
    List<String> SESSION_PERMISSIONS = List.of("bootstrap:status", "bootstrap:create-first-admin");

    /**
     * Returns the minimum public bootstrap status.
     *
     * @return status view without secret material
     */
    BootstrapStatusView status();

    /**
     * Creates the first formal platform administrator, and spends the bootstrap session that asked for it.
     *
     * @param command creation command naming the runtime-verified bootstrap session
     * @return non-sensitive creation result
     * @throws PlatformBootstrapAdministrationException {@code bootstrap_disabled}, {@code bootstrap_closed},
     *     {@code bootstrap_session_invalid}, {@code bootstrap_email_registered},
     *     {@code notification_provider_missing} or {@code setup_base_url_not_configured}
     */
    PlatformAdminCreationView createFirstAdmin(CreateFirstPlatformAdminCommand command);
}
