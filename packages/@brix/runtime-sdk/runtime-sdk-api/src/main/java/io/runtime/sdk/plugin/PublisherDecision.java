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
package io.runtime.sdk.plugin;

import java.util.Objects;

/**
 * Why the runtime accepted the event's publisher for this subscription (root §5: access of an event
 * names the allowed publisher, it is not a synchronous authorization).
 *
 * <p>The runtime delivers an event only when its producer is the plugin whose manifest declares the
 * event type under {@code events.publishes}.</p>
 *
 * @param producerPluginId the plugin that published the event
 * @param publisherPolicyRef the subscription's publisher policy, {@code <pluginId>-owner}
 * @since 3.2.0
 */
public record PublisherDecision(String producerPluginId, String publisherPolicyRef) {

    public PublisherDecision {
        Objects.requireNonNull(producerPluginId, "producerPluginId must not be null");
        Objects.requireNonNull(publisherPolicyRef, "publisherPolicyRef must not be null");
    }
}
