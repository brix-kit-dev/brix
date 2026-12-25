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
package io.infra.adapter.persistence.jpa.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Host Profile settings of the owner persistence adapter ({@code brix.persistence.*}).
 *
 * <p>The values below are the profile defaults; a Host Profile overrides them per environment.</p>
 */
@ConfigurationProperties(prefix = "brix.persistence")
public class PersistenceProperties {

    /**
     * The longest an owner transaction may last (root blueprint BRX-RS-DATA-011). Statements, including
     * pessimistic lock waits, are cancelled when it expires, or earlier, when the time of the call is up.
     */
    private Duration transactionTimeout = Duration.ofSeconds(30);

    public Duration getTransactionTimeout() {
        return transactionTimeout;
    }

    public void setTransactionTimeout(Duration transactionTimeout) {
        this.transactionTimeout = transactionTimeout;
    }
}
