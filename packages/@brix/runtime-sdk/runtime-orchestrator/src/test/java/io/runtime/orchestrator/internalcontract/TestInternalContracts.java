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
package io.runtime.orchestrator.internalcontract;

import tools.jackson.databind.json.JsonMapper;

import io.runtime.orchestrator.capability.DefaultCapabilityRegistry;
import io.runtime.orchestrator.endpoint.ContractWrites;
import io.runtime.orchestrator.persistence.OwnerPersistenceProvider;

/** The host's internal contract binder as a test without replayed writes needs it. */
public final class TestInternalContracts {

    private TestInternalContracts() {
    }

    /**
     * Returns the binder of a host whose modules have no database.
     *
     * @param registry the host's capabilities
     * @return the binder
     */
    public static InternalContractBinder binder(DefaultCapabilityRegistry registry) {
        return binder(registry, OwnerPersistenceProvider.none());
    }

    /**
     * Returns the binder of a host.
     *
     * @param registry the host's capabilities
     * @param owners the owners' persistence
     * @return the binder
     */
    public static InternalContractBinder binder(DefaultCapabilityRegistry registry, OwnerPersistenceProvider owners) {
        return new InternalContractBinder(registry, registry, TestInternalContracts.class.getClassLoader(), owners,
            new ContractWrites(() -> null, JsonMapper.builder().build()));
    }
}
