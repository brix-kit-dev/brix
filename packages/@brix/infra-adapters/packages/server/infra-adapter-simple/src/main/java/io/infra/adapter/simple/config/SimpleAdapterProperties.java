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
package io.infra.adapter.simple.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Simple Adapter Configuration Properties
 * 
 * <p>Configures various parameters for in-memory adapters.</p>
 * 
 * @author Brix Team
 * @since 3.0.0
 */
@ConfigurationProperties(prefix = "brix.infra.simple")
public class SimpleAdapterProperties {

    /**
     * Whether to enable Simple in-memory adapter
     * 
     * <p>When set to {@code true}, activates the in-memory capability adapters,
     * suitable for local development and testing scenarios. Disabled by default.</p>
     */
    private boolean enabled = false;

    /**
     * State store configuration
     */
    private StateStoreConfig stateStore = new StateStoreConfig();

    /**
     * Distributed lock configuration
     */
    private LockConfig lock = new LockConfig();

    // ==================== Getters & Setters ====================

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public StateStoreConfig getStateStore() {
        return stateStore;
    }

    public void setStateStore(StateStoreConfig stateStore) {
        this.stateStore = stateStore;
    }

    public LockConfig getLock() {
        return lock;
    }

    public void setLock(LockConfig lock) {
        this.lock = lock;
    }

    // ==================== Inner Configuration Classes ====================

    /**
     * State store configuration
     */
    public static class StateStoreConfig {
        /**
         * Maximum cache entries
         */
        private int maxSize = 10_000;

        /**
         * Default expiration time
         */
        private Duration defaultTtl = Duration.ofHours(1);

        public int getMaxSize() {
            return maxSize;
        }

        public void setMaxSize(int maxSize) {
            this.maxSize = maxSize;
        }

        public Duration getDefaultTtl() {
            return defaultTtl;
        }

        public void setDefaultTtl(Duration defaultTtl) {
            this.defaultTtl = defaultTtl;
        }
    }

    /**
     * Distributed lock configuration
     */
    public static class LockConfig {
        /**
         * Whether to use fair lock
         */
        private boolean fair = false;

        public boolean isFair() {
            return fair;
        }

        public void setFair(boolean fair) {
            this.fair = fair;
        }
    }
}
