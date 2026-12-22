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

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** A Spring controller, as older plugins wrote them; root BRX-RS-MANIFEST-021 forbids it. */
@RestController
public class TestPluginController {

    /**
     * Answers beside the runtime's dispatcher, under no policy a manifest declares.
     *
     * @return the answer
     */
    @GetMapping("/spring-controller")
    public String answer() {
        return "served beside the dispatcher";
    }
}
