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
 * @file Plugin-Related Type Definitions
 * @description Defines core types for the plugin system: entry, lifecycle, context, and the routes and menus it contributes
 * @module @brix-sdk/runtime-sdk-api-web/types/plugin
 * @version 3.2.1
 *
 * [v3.2.1 Changes]
 * - Removed React dependency, using framework-agnostic ComponentType definition (v3.0.4 architectural constraint fix)
 *
 * [v3.2 Changes]
 * Extracted from index.ts into a standalone type file.
 *
 * [Design Principles]
 * - Framework-agnostic: no dependency on React/Vue/Angular or other UI frameworks
 */

import type { CapabilityRegistry } from './capability';

/**
 * Framework-Agnostic Component Type
 * 
 * <p>v3.0.4 architectural constraint fix: contract layer does not depend on any UI framework.
 * Actual component types are defined by specific adapters or React binding layer.</p>
 * 
 * <p>Usage:</p>
 * <ul>
 *   <li>In React projects, use type definitions from @brix-sdk/runtime-sdk-react</li>
 *   <li>In Vue projects, use type definitions from @brix-sdk/runtime-sdk-vue</li>
 *   <li>In framework-agnostic scenarios, use unknown and handle at runtime</li>
 * </ul>
 */
export type ComponentType = unknown;

// =========================================
// Plugin Status
// =========================================

/**
 * Plugin Status
 *
 * <p>Describes the current state of a plugin in its lifecycle.</p>
 */
export type PluginStatus =
  | 'registered'    // Registered
  | 'loading'       // Loading
  | 'loaded'        // Loaded
  | 'activating'    // Activating
  | 'active'        // Active
  | 'deactivating'  // Deactivating
  | 'inactive'      // Inactive
  | 'error';        // Error state

// =========================================
// Plugin Entry Configuration
// =========================================

/**
 * Plugin Entry Configuration
 *
 * <p>Defines the loading entry point and basic information for a plugin.</p>
 */
export interface PluginEntry {
  /** Plugin unique identifier */
  readonly id: string;

  /** Plugin name */
  readonly name: string;

  /** Plugin version */
  readonly version: string;

  /** Plugin loader function */
  readonly loader: () => Promise<PluginLifecycle>;

  /** List of dependent plugin IDs */
  readonly dependencies?: string[];

  /** Plugin configuration */
  readonly config?: Record<string, unknown>;
}

// =========================================
// Plugin Lifecycle
// =========================================

/**
 * Plugin Lifecycle Interface
 *
 * <p>Defines callback methods for plugin activation and deactivation.</p>
 */
export interface PluginLifecycle {
  /**
   * Called When Plugin Activates
   *
   * <p>Initialize plugin resources, register capabilities, contribute routes, etc. in this method.</p>
   *
   * @param context Plugin context
   */
  activate(context: PluginContext): void | Promise<void>;

  /**
   * Called When Plugin Deactivates
   *
   * <p>Clean up plugin resources, unsubscribe, etc. in this method.</p>
   */
  deactivate?(): void | Promise<void>;
}

// =========================================
// Plugin Context
// =========================================

/**
 * Plugin Context
 *
 * <p>Runtime context provided to plugins, containing capability registry and contribution methods.</p>
 */
export interface PluginContext {
  /** Plugin ID */
  readonly pluginId: string;

  /** Capability registry */
  readonly registry: CapabilityRegistry;

  /** Contribute routes */
  contributeRoutes?(routes: RouteContribution[]): void;

  /** Contribute menus */
  contributeMenus?(menus: MenuContribution[]): void;
}

// =========================================
// Route Contribution
// =========================================

/**
 * Route Contribution
 *
 * <p>Route configuration contributed by plugins to the Host.</p>
 */
export interface RouteContribution {
  /** Route path */
  path: string;

  /** Route component */
  component: ComponentType;

  /** Exact match */
  exact?: boolean;
}

// =========================================
// Menu Contribution
// =========================================

/**
 * Menu Contribution
 *
 * <p>Menu configuration contributed by plugins to the Host.</p>
 */
export interface MenuContribution {
  /** Menu ID */
  id: string;

  /** Menu label */
  label: string;

  /** Menu icon */
  icon?: string;

  /** Menu path */
  path?: string;

  /** Sub-menus */
  children?: MenuContribution[];
}
