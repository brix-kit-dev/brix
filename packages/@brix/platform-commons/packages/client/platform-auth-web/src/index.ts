/**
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
/**
 * @file platform-auth-web
 * @description Web AuthCapability implementation package.
 * @module @brix-sdk/platform-auth-web
 * @version 3.2.0
 *
 * The AuthCapability implementation, and the session and tenant of a console that
 * runs on the host's BFF. It has no UI: signing in happens on the host's pages,
 * @brix-sdk/platform-hosted-login-web.
 */

export { 
  AuthCapabilityImpl, 
  type AuthCapabilityConfig, 
  type InternalAuthState, 
  type AuthChangeHandler,
} from './AuthCapabilityImpl';
export {
  BffError,
  createBffSessionAuthState,
  type BffContextOption,
  type BffSessionAuthState,
  type BffSessionAuthStateOptions,
  type ConfirmationStep,
  type IdentityConfirmation,
} from './BffSessionAuthState';
export { createBffTenantCapability } from './BffTenantCapability';
