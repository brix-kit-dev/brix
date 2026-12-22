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

import java.lang.reflect.Proxy;

import org.springframework.beans.factory.FactoryBean;

/** Makes a repository bean the way Spring Data's own factory bean does: it names the interface and builds a proxy. */
final class TestRepositoryFactory implements FactoryBean<Object> {

    private final Class<?> repository;

    TestRepositoryFactory(Class<?> repository) {
        this.repository = repository;
    }

    @Override
    public Object getObject() {
        return Proxy.newProxyInstance(repository.getClassLoader(), new Class<?>[] {repository},
            (proxy, method, arguments) -> switch (method.getName()) {
                case "toString" -> "proxy of " + repository.getName();
                case "hashCode" -> System.identityHashCode(proxy);
                case "equals" -> proxy == arguments[0];
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }

    @Override
    public Class<?> getObjectType() {
        return repository;
    }
}
