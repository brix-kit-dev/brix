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
import { describe, expect, it } from 'vitest';
import * as orchestrator from './index';

describe('what the package offers a host', () => {
  // BRX-FE-ROUTE-001: routes come from a checked UI manifest or from the host's composition, so nothing here asks a
  // server which plugins exist or where their code lies (standard-link plan D294).
  it('is the composition bootstrap and the runtime behind it, and no plugin discovery', () => {
    expect(Object.keys(orchestrator).sort()).toEqual([
      'CapabilityAssembler',
      'CapabilityRegistryImpl',
      'FrontendHostCapabilityResolutionError',
      'FrontendHostCompositionError',
      'GovernanceEnforcer',
      'PluginManager',
      'WebUIRuntime',
      'bootstrapFrontendHost',
      'createCapabilityAssembler',
      'createWebUIRuntime',
      'publishFrontendRouteSnapshot',
      'validateCapabilityAccess',
      'validateFrontendHostComposition',
    ]);
  });
});
