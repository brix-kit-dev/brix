/*
 * Copyright 2026 Runtime SDK Authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */
package io.runtime.orchestrator.event;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.runtime.orchestrator.command.CommandDelivery;
import io.runtime.orchestrator.command.CommandMessages;
import io.runtime.orchestrator.event.conformance.PayloadWiring;
import io.runtime.orchestrator.outbox.OutboxRelayAutoConfiguration;

/**
 * The deliveries read every payload with the platform's payload codec: no host's mapper reaches them, through the
 * relay's auto-configuration or otherwise (standard-link plan D233).
 */
class MessagePayloadsWiringTest {

    @Test
    void theDeliveriesTheTransportAndTheRelaysAutoConfigurationTakeNoMapper() {
        assertEquals(List.of(), PayloadWiring.mappersTakenBy(EventDelivery.class, CommandDelivery.class,
            CommandMessages.class, InProcessEventTransport.class, OutboxRelayAutoConfiguration.class));
    }
}
