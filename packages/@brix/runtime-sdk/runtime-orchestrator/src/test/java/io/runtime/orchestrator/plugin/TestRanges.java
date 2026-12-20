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
package io.runtime.orchestrator.plugin;

import io.runtime.manifest.version.BrixRange;

/** The version ranges the plugins and modules of these tests declare. */
public final class TestRanges {

    /** The runtime versions they support; the SDK the tests run with is one of them. */
    public static final BrixRange RUNTIME = BrixRange.parse(">=3.2.0 <4.0.0");

    /** The releases of a contract's first major version. */
    public static final BrixRange V1 = BrixRange.parse(">=1.0.0 <2.0.0");

    private TestRanges() {
    }
}
