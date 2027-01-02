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
 * @file Platform Frame Web Module Entry
 * @description The frame of a console: the layout for signed-in pages, and the theme
 * @module @brix-sdk/platform-frame-web
 * @version 3.3.0
 *
 * [Module Description]
 * - layouts/ProtectedLayout: header, side menu (a drawer on a narrow screen) and content; it takes every component
 *   from useUI(), so it depends on no component library
 * - components/: the parts that it is made of
 * - theme/: ThemeCapabilityImpl, its store and the default preset
 * - storage/: where the theme is remembered
 *
 * Pages come from the plugins and routes from the host's composition, not from this package.
 */

export {
  ProtectedLayout,
  type ProtectedLayoutProps,
  type LayoutDimensions,
  type LayoutBranding,
  type LayoutUser,
} from './layouts/ProtectedLayout';

export { AppHeader, type AppHeaderProps } from './components/AppHeader';
export { AppSidebar, type AppSidebarProps, type SidebarMenuItem } from './components/AppSidebar';

export { useViewportBelow } from './hooks/useViewportBelow';

export { ThemeCapabilityImpl, type ThemeCapabilityConfig } from './theme/ThemeCapabilityImpl';
export { ThemeStore, type ThemeStoreConfig, type ThemeChangeListener } from './theme/ThemeStore';
export { defaultPreset } from './theme/presets/defaultPreset';

export type { StorageAdapter } from './storage';
export { LocalStorageAdapter, defaultStorage } from './storage';
