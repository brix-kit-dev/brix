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

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;

import io.runtime.sdk.plugin.BrixHealth;
import io.runtime.sdk.plugin.BrixPlugin;
import io.runtime.sdk.plugin.PluginBootstrapContext;
import io.runtime.sdk.plugin.PluginContext;

/**
 * Public test provider discovered through Java ServiceLoader. It asks Spring for a bean that every host has, which the
 * runtime must not give it.
 */
public final class ServiceLoadedTestPlugin implements BrixPlugin {

    private static volatile Environment fromSpring;

    @Autowired(required = false)
    void takeFromSpring(Environment hostBean) {
        fromSpring = hostBean;
    }

    /** What Spring put into a plugin of this class. */
    public static Environment fromSpring() {
        return fromSpring;
    }

    @Override
    public void configure(PluginBootstrapContext bootstrap) {
    }

    @Override
    public void onStart(PluginContext context) {
    }

    @Override
    public void onStop() {
    }

    @Override
    public BrixHealth health() {
        return BrixHealth.up();
    }
}
