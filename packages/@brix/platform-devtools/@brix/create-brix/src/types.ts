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
 * @file types.ts
 * @description What a governed scaffold is made from
 * @module @brix-sdk/create-brix
 */

/** What create-brix generates. */
export type GovernedScaffoldKind = 'plugin' | 'operational' | 'ui';

/**
 * Configuration for a governed Phase 7 scaffold.
 */
export interface GovernedScaffoldConfig {
  /** Scaffold kind */
  kind: GovernedScaffoldKind;
  /** Kebab-case module name without a repository path */
  name: string;
  /** Display name */
  displayName: string;
  /** Description */
  description: string;
  /** Owning team or module owner */
  owner: string;
  /** Vendor id used by descriptors */
  vendor: string;
  /** SPDX license id */
  license: string;
  /** Scaffolded module version */
  version: string;
  /** Exact Runtime/L2A version used at build time */
  runtimeVersion: string;
  /** Brix Range v1 runtime support range */
  runtimeRange: string;
  /** Output directory */
  outputDir: string;
  /** Endpoint permission id */
  permissionId: string;
  /** HTTP path the ui scaffold reads */
  endpointPath: string;
  /** Index signature for template rendering */
  [key: string]: unknown;
}

/**
 * Template context for governed Phase 7 scaffolds.
 */
export interface GovernedScaffoldTemplateContext extends GovernedScaffoldConfig {
  /** PascalCase class or component prefix */
  classPrefix: string;
  /** Java package name */
  packageName: string;
  /** Java package path */
  packagePath: string;
  /** NPM package name for UI artifacts */
  npmPackageName: string;
  /** Module id written to descriptors */
  moduleId: string;
  /** Storage id using root blueprint storage-id constraints */
  storageId: string;
  /** Descriptor resource path */
  descriptorPath: string;
  /** Index signature for template rendering */
  [key: string]: unknown;
}
