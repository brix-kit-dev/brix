/*
 * Copyright 2026 Brix Platform Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.brix.platform.identity;

import io.brix.platform.identity.event.SecurityNoticeHandler;
import io.brix.platform.identity.repository.IdentityRepository;
import io.brix.platform.identity.repository.PlatformPasskeyRepository;
import io.runtime.sdk.capability.NotificationCapability;
import io.runtime.sdk.capability.PersistenceCapability;
import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.PluginBootstrapContext;
import io.runtime.sdk.plugin.PluginContext;

/**
 * Runtime Shell plugin entry for the platform identity Data Owner.
 *
 * <p>Its services are reached through the capabilities and internal contracts it provides. The one handler it binds
 * takes the owner's own audit facts and sends the mails that tell platform administrators what happened to their
 * account.</p>
 */
public final class PlatformIdentityPlugin implements BrixPlugin {

    /** Handler of the {@code identity-security-notice} subscription. */
    public static final String HANDLER_SECURITY_NOTICE = "identity-security-notice.v1";

    @Override
    public void configure(PluginBootstrapContext bootstrap) {
        bootstrap.bindEventHandlerFactory(
            HANDLER_SECURITY_NOTICE,
            context -> new SecurityNoticeHandler(
                context.require(PersistenceCapability.class).repository(IdentityRepository.class),
                context.require(PersistenceCapability.class).repository(PlatformPasskeyRepository.class),
                () -> context.find(NotificationCapability.class).orElseThrow(() -> new IllegalStateException(
                    "The Host has no NotificationCapability, so platform administrators cannot be told by mail"))));
    }

    @Override
    public void onStart(PluginContext context) {
        // No managed resources in the source-module bootstrap slice.
    }

    @Override
    public void onStop() {
        // No managed resources in the source-module bootstrap slice.
    }

    @Override
    public BrixHealth health() {
        return BrixHealth.up();
    }
}
