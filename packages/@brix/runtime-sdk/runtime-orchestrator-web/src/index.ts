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
 * @file runtime-orchestrator-web module entry
 * @description Starts a web host from its composition
 * @module @brix-sdk/runtime-orchestrator-web
 * @version 3.2.0
 *
 * - bootstrapFrontendHost: checks the host's composition, starts the runtime, answers the routes and menus to publish
 * - WebUIRuntime, PluginManager, CapabilityRegistryImpl, CapabilityAssembler: the runtime behind it
 * - GovernanceEnforcer: the host's limits on capabilities, events and the user interface
 *
 * Routes come from the composition (frontend blueprint BRX-FE-ROUTE-001); nothing here asks a server which plugins
 * exist.
 */

// ============================================================================
// Core Runtime
// ============================================================================
export {
  WebUIRuntime,
  createWebUIRuntime,
  type WebUIRuntimeConfig,
  type RuntimeStatus,
} from './WebUIRuntime';

export {
  FrontendHostCapabilityResolutionError,
  FrontendHostCompositionError,
  bootstrapFrontendHost,
  validateFrontendHostComposition,
  type FrontendHostBootstrapOptions,
  type FrontendHostBootstrapResult,
  type FrontendHostCapabilityBinding,
  type FrontendHostCapabilityDeclaration,
  type FrontendHostComposition,
  type FrontendHostCompositionDiagnostic,
  type FrontendHostKind,
  type FrontendHostMenuSnapshotEntry,
  type FrontendHostPublishedRouteSnapshot,
  type FrontendHostRouteAdmissionOptions,
  type FrontendHostRouteAdmissionSubject,
  type FrontendHostRouteDeclaration,
  type FrontendHostRouteSnapshotEntry,
  type FrontendHostRouteSnapshotSource,
  type FrontendHostRuntimeContextDeclaration,
  type FrontendHostRuntimeDeclaration,
  type RoutePublicationMode,
  publishFrontendRouteSnapshot,
} from './host-bootstrap';

// ============================================================================
// Capability Registry Implementation
// ============================================================================
export { CapabilityRegistryImpl } from './CapabilityRegistryImpl';

// ============================================================================
// Plugin Manager
// ============================================================================
export {
  PluginManager,
  type PluginManagerConfig,
} from './PluginManager';

// ============================================================================
// Capability Assembler
// ============================================================================
export {
  CapabilityAssembler,
  createCapabilityAssembler,
  validateCapabilityAccess,
  type CapabilityAssemblerConfig,
  type CapabilityFactory,
  type CapabilityFactoryDeps,
  type CapabilityAccessWhitelist,
} from './CapabilityAssembler';

// ============================================================================
// Governance (Phase 2.8)
// ============================================================================
export {
  GovernanceEnforcer,
  type GovernanceViolation,
  type GovernanceConfig,
  type CapabilityWhitelist,
  type EventRoutingRules,
  type EventRoutingRule,
  type UIBudget,
} from './governance';
