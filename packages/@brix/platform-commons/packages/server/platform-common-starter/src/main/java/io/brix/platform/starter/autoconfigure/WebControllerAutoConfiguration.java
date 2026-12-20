/*
 * Copyright 2026 Brix Platform Authors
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
package io.brix.platform.starter.autoconfigure;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Import;

import io.brix.platform.starter.audit.AuditAspect;
import io.brix.platform.starter.audit.AuditableAspect;
import io.brix.platform.starter.resilience.CircuitProtectedAspect;
import io.brix.platform.starter.resilience.ResilienceProperties;
import io.brix.platform.starter.web.GlobalExceptionHandler;

/**
 * What the starter puts around a web host's Spring MVC controllers, the runtime's HTTP Dispatcher among them:
 * {@link GlobalExceptionHandler} answers what they throw, {@link AuditAspect} logs their calls, and
 * {@link AuditableAspect} and {@link CircuitProtectedAspect} serve the two annotations of the same names.
 *
 * <p>Each is named here. The starter scans no package, so a class added to it becomes a bean only where an
 * auto-configuration says so.</p>
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import({GlobalExceptionHandler.class, AuditAspect.class, AuditableAspect.class, CircuitProtectedAspect.class,
        ResilienceProperties.class})
public class WebControllerAutoConfiguration {
}
