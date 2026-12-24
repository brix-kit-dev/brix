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
 * @file generator.ts
 * @description Writes a governed plugin, operational or UI module from its templates
 * @module @brix-sdk/create-brix
 */

import { mkdir, writeFile, readFile, readdir } from 'fs/promises';
import { join, dirname } from 'path';
import { fileURLToPath } from 'url';
import ejs from 'ejs';
import { contains, parseRange, parseVersion } from './brix-range.js';
import type { GovernedScaffoldConfig, GovernedScaffoldKind, GovernedScaffoldTemplateContext } from './types.js';

const TEMPLATES_DIR = join(dirname(fileURLToPath(import.meta.url)), '..', 'templates');
const NAME_PATTERN = /^[a-z][a-z0-9-]*$/;
// Free text the templates write unquoted into YAML, inside JSON strings and into Java and TypeScript comments: letters
// of any script, digits, spaces and a few marks, so that no value can break or change a generated file.
const TEXT_PATTERN = /^[\p{L}\p{N}][\p{L}\p{N} .,()_+/-]*$/u;
const STORAGE_ID_MAX_LENGTH = 31;
const DEFAULT_RUNTIME_VERSION = '3.2.0';
const DEFAULT_RUNTIME_RANGE = '>=3.2.0 <4.0.0';

/** Generates one governed module into the directory of its id. */
export async function generateGovernedScaffold(config: GovernedScaffoldConfig): Promise<void> {
  const context = buildGovernedScaffoldContext(config);
  const outputDir = join(config.outputDir, context.moduleId);

  await mkdir(outputDir, { recursive: true });
  await renderTemplateTree(`governed/${context.kind}`, outputDir, context);
  await renderTemplateTree('governed/common', outputDir, context);
}

function buildGovernedScaffoldContext(config: GovernedScaffoldConfig): GovernedScaffoldTemplateContext {
  validateGovernedScaffoldConfig(config);
  const moduleId = moduleIdFor(config.kind, config.name);
  const classPrefix = toPascalCase(config.name);
  const storageId = toStorageId(moduleId);
  const packageName = packageNameFor(config.kind, config.name);
  const descriptorPath = descriptorPathFor(config.kind);

  return {
    ...config,
    classPrefix,
    packageName,
    packagePath: packageName.replace(/\./g, '/'),
    npmPackageName: `@brix-sdk/${moduleId}`,
    moduleId,
    storageId,
    descriptorPath,
  };
}

function validateGovernedScaffoldConfig(config: GovernedScaffoldConfig): void {
  if (!NAME_PATTERN.test(config.name)) {
    throw new Error('Phase 7 scaffold name must be kebab-case and start with a lowercase letter');
  }
  if (!config.displayName.trim()) {
    throw new Error('Phase 7 scaffold displayName is required');
  }
  if (!config.description.trim()) {
    throw new Error('Phase 7 scaffold description is required');
  }
  if (!config.owner.trim()) {
    throw new Error('Phase 7 scaffold owner is required');
  }
  if (!config.vendor.trim()) {
    throw new Error('Phase 7 scaffold vendor is required');
  }
  if (!config.license.trim()) {
    throw new Error('Phase 7 scaffold license is required');
  }
  const text: Record<string, string> = {
    displayName: config.displayName,
    description: config.description,
    owner: config.owner,
    vendor: config.vendor,
    license: config.license,
  };
  for (const [field, value] of Object.entries(text)) {
    if (!TEXT_PATTERN.test(value)) {
      throw new Error(`Phase 7 scaffold ${field} may hold letters, digits, spaces and . , ( ) _ + / - only`);
    }
  }
  // A host refuses a manifest whose versions do not read, or whose range leaves out the runtime it is built against.
  readField('version', config.version, parseVersion);
  const runtimeVersion = readField('runtimeVersion', config.runtimeVersion, parseVersion);
  if (!contains(readField('runtimeRange', config.runtimeRange, parseRange), runtimeVersion)) {
    throw new Error(`Phase 7 scaffold runtimeRange ${config.runtimeRange} does not hold runtimeVersion `
      + config.runtimeVersion);
  }
  if (!config.endpointPath.startsWith('/')) {
    throw new Error('Phase 7 scaffold endpointPath must be absolute');
  }
}

function readField<T>(field: string, text: string, parse: (text: string) => T): T {
  try {
    return parse(text);
  } catch (error) {
    throw new Error(`Phase 7 scaffold ${field}: ${(error as Error).message}`);
  }
}

function moduleIdFor(kind: GovernedScaffoldKind, name: string): string {
  if (kind === 'plugin') {
    return name.startsWith('app-') ? name : `app-${name}`;
  }
  if (kind === 'operational') {
    return name.startsWith('platform-') ? name : `platform-${name}`;
  }
  return name.endsWith('-ui-web') ? name : `${name}-ui-web`;
}

function packageNameFor(kind: GovernedScaffoldKind, name: string): string {
  const normalized = name.replace(/-/g, '.');
  if (kind === 'plugin') {
    return `io.brix.app.${normalized.replace(/^app\./, '')}`;
  }
  if (kind === 'operational') {
    return `io.brix.platform.${normalized.replace(/^platform\./, '')}`;
  }
  return `io.brix.ui.${normalized.replace(/\.ui\.web$/, '')}`;
}

function descriptorPathFor(kind: GovernedScaffoldKind): string {
  if (kind === 'plugin') {
    return 'src/main/resources/META-INF/brix/plugin-manifest.yaml';
  }
  if (kind === 'operational') {
    return 'src/main/resources/META-INF/brix/platform-operational.yaml';
  }
  return 'ui-manifest.yaml';
}

function toPascalCase(value: string): string {
  return value
    .replace(/^(app-|platform-)/, '')
    .replace(/-ui-web$/, '')
    .split('-')
    .filter(Boolean)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join('');
}

function toStorageId(value: string): string {
  const storageId = value.replace(/-/g, '_').replace(/^app_/, '');
  if (storageId.length <= STORAGE_ID_MAX_LENGTH) {
    return storageId;
  }
  return storageId.slice(0, STORAGE_ID_MAX_LENGTH);
}

async function renderTemplateTree(
  templateRoot: string,
  outputRoot: string,
  context: GovernedScaffoldTemplateContext,
): Promise<void> {
  const fullRoot = join(TEMPLATES_DIR, templateRoot);
  const entries = await readdir(fullRoot, { withFileTypes: true });
  for (const entry of entries) {
    const source = join(fullRoot, entry.name);
    const renderedName = ejs.render(entry.name.replace(/\.ejs$/, ''), context);
    const target = join(outputRoot, renderedName);
    if (entry.isDirectory()) {
      await renderTemplateTree(join(templateRoot, entry.name), target, context);
    } else {
      const template = await readFile(source, 'utf-8');
      const content = ejs.render(template, context, { escape: escaperFor(target) });
      await mkdir(dirname(target), { recursive: true });
      await writeFile(target, content, 'utf-8');
    }
  }
}

/**
 * How {@code <%= %>} escapes a value for the file it is written into: XML escaping for XML; YAML, JSON, Java,
 * TypeScript and Markdown take the value as it is, so that a range such as {@code >=3.2.0 <4.0.0} is not written as
 * {@code &gt;=3.2.0 &lt;4.0.0}. The values themselves are checked when the config is validated.
 */
function escaperFor(target: string): ((value: unknown) => string) | undefined {
  return target.endsWith('.xml') ? undefined : (value: unknown) => (value == null ? '' : String(value));
}

/** What a module is made from when the command line names only its kind and its name. */
export function createDefaultGovernedScaffoldConfig(
  kind: GovernedScaffoldKind,
  name: string,
  outputDir: string,
): GovernedScaffoldConfig {
  const moduleId = moduleIdFor(kind, name);
  return {
    kind,
    name,
    displayName: toPascalCase(name),
    description: `${moduleId} governed Runtime Shell module`,
    owner: 'architecture-governance',
    vendor: 'brix',
    license: 'Apache-2.0',
    version: '0.1.0',
    runtimeVersion: DEFAULT_RUNTIME_VERSION,
    runtimeRange: DEFAULT_RUNTIME_RANGE,
    outputDir,
    permissionId: `${moduleId}:read`,
    endpointPath: kind === 'operational' ? `/api/platform/${name}/status` : `/api/v1/${name}/status`,
  };
}
