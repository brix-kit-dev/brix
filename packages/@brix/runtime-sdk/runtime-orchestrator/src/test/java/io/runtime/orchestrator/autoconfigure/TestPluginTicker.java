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
package io.runtime.orchestrator.autoconfigure;

import org.springframework.scheduling.annotation.Scheduled;

/** A Spring {@code @Scheduled} method, as older plugins wrote them; root BRX-RS-MANIFEST-026 forbids it. */
public class TestPluginTicker {

    /** Would run on Spring's scheduler, beside the runtime's tasks. */
    @Scheduled(fixedDelay = 60_000)
    public void tick() {
        // Nothing: the Host refuses to start before anything could run it.
    }
}
