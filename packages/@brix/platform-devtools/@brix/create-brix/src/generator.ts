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
 * @description Code Generator
 * @module @brix-sdk/create-brix
 * @version 3.0
 * 
 * v3.0 Changes:
 * - Added generateApp function to support creating v3.0 business application modules
 * - Added buildAppContext to build App template context
 * - Added App template series (api/core/ui/app/manifest)
 */

import { mkdir, writeFile, readFile, readdir, stat } from 'fs/promises';
import { join, dirname, relative } from 'path';
import { fileURLToPath } from 'url';
import ejs from 'ejs';
import { contains, parseRange, parseVersion } from './brix-range.js';
import type { 
  PluginConfig, 
  ServiceConfig, 
  PluginTemplateContext, 
  ServiceTemplateContext,
  AppConfig,
  AppTemplateContext,
  GovernedScaffoldConfig,
  GovernedScaffoldTemplateContext,
  GovernedScaffoldKind,
  LegacyScanFinding,
  LegacyScanReport,
} from './types.js';

const __filename = fileURLToPath(import.meta.url);
const __dirname = dirname(__filename);
const TEMPLATES_DIR = join(__dirname, '..', 'templates');
const SDK_VERSION = '3.2.0';
const LEGACY_TEMPLATE_FREEZE_MESSAGE =
  'create-brix legacy template generation is disabled by Runtime Shell v3.0.10 Phase 0. ' +
  'Existing templates are legacy/migration-only until the governed plugin, operational, and UI templates are delivered.';

function assertLegacyTemplateGenerationFrozen(kind: string): never {
  throw new Error(`${kind}: ${LEGACY_TEMPLATE_FREEZE_MESSAGE}`);
}

const NAME_PATTERN = /^[a-z][a-z0-9-]*$/;
// Free text the templates write unquoted into YAML, inside JSON strings and into Java and TypeScript comments: letters
// of any script, digits, spaces and a few marks, so that no value can break or change a generated file.
const TEXT_PATTERN = /^[\p{L}\p{N}][\p{L}\p{N} .,()_+/-]*$/u;
const STORAGE_ID_MAX_LENGTH = 31;
const DEFAULT_RUNTIME_VERSION = '3.2.0';
const DEFAULT_RUNTIME_RANGE = '>=3.2.0 <4.0.0';

const LEGACY_SCAN_RULES: readonly {
  readonly id: string;
  readonly severity: LegacyScanFinding['severity'];
  readonly rule: string;
  readonly pattern: RegExp;
  readonly guidance: string;
}[] = [
  {
    id: 'PH7-C-001',
    severity: 'blocking',
    rule: 'legacy-module-manifest',
    pattern: /module-manifest\.ya?ml|startup-order|startupOrder/,
    guidance: 'Move active declarations to META-INF/brix/plugin-manifest.yaml, META-INF/brix/platform-operational.yaml, or ui-manifest.yaml.',
  },
  {
    id: 'PH7-C-002',
    severity: 'blocking',
    rule: 'spring-controller-scaffold',
    pattern: /@RestController|@RequestMapping|@Controller\b|ComponentScan|EnableJpaRepositories|EntityScan/,
    guidance: 'Expose Runtime Entry declarations through descriptor plus Runtime dispatcher binding instead of Spring MVC scanning.',
  },
  {
    id: 'PH7-C-003',
    severity: 'blocking',
    rule: 'infra-client-scaffold',
    pattern: /KafkaTemplate|KafkaProducer|RabbitTemplate|DataSource|JdbcTemplate|EntityManager|fetch\s*\(|axios\b/,
    guidance: 'Use Capability Contract boundaries and generated HttpCapability or reliable messaging contracts.',
  },
  {
    id: 'PH7-C-004',
    severity: 'blocking',
    rule: 'vendor-ui-scaffold',
    pattern: /@mui\/material|@mui\/icons-material|antd\b|element-plus|sx\s*=/,
    guidance: 'Use BrixUI through useUI() and semantic tokens through useTheme().tokens.',
  },
  {
    id: 'PH7-C-005',
    severity: 'blocking',
    rule: 'temporary-marker',
    pattern: /\bTODO\b|\bFIXME\b|\bplaceholder\b|\bfake\b|\bmock\b/i,
    guidance: 'Remove temporary markers and generated non-production data paths before a module can leave migration inventory.',
  },
];

/**
 * Generate a Runtime Shell v3.0.10 governed scaffold.
 */
export async function generateGovernedScaffold(config: GovernedScaffoldConfig): Promise<void> {
  const context = buildGovernedScaffoldContext(config);
  const outputDir = join(config.outputDir, context.moduleId);

  await mkdir(outputDir, { recursive: true });
  await renderTemplateTree(`governed/${context.kind}`, outputDir, context);
  await renderTemplateTree('governed/common', outputDir, context);

  if (context.writeMigrationPlan) {
    await renderTemplate(
      'governed/migration/migration-plan.yaml.ejs',
      join(outputDir, 'migration', 'phase7-migration-plan.yaml'),
      context,
    );
  }
}

/**
 * Scan a tree for legacy scaffold structures.
 */
export async function scanLegacyScaffold(root: string): Promise<LegacyScanReport> {
  const findings: LegacyScanFinding[] = [];
  await scanLegacyDirectory(root, root, findings);
  findings.sort((left, right) => left.path.localeCompare(right.path) || left.id.localeCompare(right.id));

  return {
    apiVersion: 'brix.io/phase7-legacy-scan/v1',
    root,
    generatedAt: new Date().toISOString(),
    findings,
    migrationBatches: [
      'batch-1-descriptor-resource-paths',
      'batch-2-runtime-entry-binding',
      'batch-3-frontend-layering-and-ui-manifest',
      'batch-4-reliable-message-and-data-owner-evidence',
    ],
  };
}

/**
 * Write a legacy scanner report as stable JSON.
 */
export async function writeLegacyScanReport(root: string, outputPath: string): Promise<LegacyScanReport> {
  const report = await scanLegacyScaffold(root);
  await mkdir(dirname(outputPath), { recursive: true });
  await writeFile(outputPath, `${JSON.stringify(report, null, 2)}\n`, 'utf-8');
  return report;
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
    date: new Date().toISOString().split('T')[0],
    classPrefix,
    packageName,
    packagePath: packageName.replace(/\./g, '/'),
    npmPackageName: `@brix-sdk/${moduleId}`,
    moduleId,
    endpointId: `${moduleId}.status.v1`,
    handlerId: `${moduleId}.status`,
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

async function scanLegacyDirectory(root: string, current: string, findings: LegacyScanFinding[]): Promise<void> {
  const entries = await readdir(current, { withFileTypes: true });
  for (const entry of entries) {
    if (entry.name === 'node_modules' || entry.name === 'dist' || entry.name === 'target') {
      continue;
    }
    const fullPath = join(current, entry.name);
    if (entry.isDirectory()) {
      await scanLegacyDirectory(root, fullPath, findings);
      continue;
    }
    await scanLegacyFile(root, fullPath, findings);
  }
}

async function scanLegacyFile(root: string, fullPath: string, findings: LegacyScanFinding[]): Promise<void> {
  const relativePath = relative(root, fullPath) || fullPath;
  const content = await readFile(fullPath, 'utf-8').catch(() => '');
  const scanTarget = `${relativePath}\n${content}`;
  for (const rule of LEGACY_SCAN_RULES) {
    if (rule.pattern.test(scanTarget)) {
      findings.push({
        id: rule.id,
        severity: rule.severity,
        path: relativePath,
        rule: rule.rule,
        guidance: rule.guidance,
      });
    }
  }
}

/**
 * Defaults for non-interactive governed scaffold commands.
 */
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
    writeMigrationPlan: true,
  };
}

/**
 * Generate Plugin Skeleton
 */
export async function generatePlugin(config: PluginConfig): Promise<void> {
  assertLegacyTemplateGenerationFrozen(`plugin ${config.name}`);

  const context = buildPluginContext(config);
  const outputDir = join(config.outputDir, config.name);
  
  // Create directory
  await mkdir(outputDir, { recursive: true });
  
  // Generate backend modules
  await generateBackendPlugin(context, outputDir);
  
  // Generate frontend modules (if needed)
  if (config.withWeb) {
    await generateFrontendModule(context, outputDir, 'web');
  }
  if (config.withMobile) {
    await generateFrontendModule(context, outputDir, 'mobile');
  }
  
  // Generate common files
  await generateCommonFiles(context, outputDir, 'plugin');
}

/**
 * Generate Service Skeleton
 */
export async function generateService(config: ServiceConfig): Promise<void> {
  assertLegacyTemplateGenerationFrozen(`service ${config.fullName}`);

  const context = buildServiceContext(config);
  const outputDir = join(config.outputDir, config.fullName);
  
  // Create directory structure
  await mkdir(outputDir, { recursive: true });
  
  // Generate service templates
  await generateServiceFiles(context, outputDir);
  
  // Generate common files
  await generateCommonFiles(context, outputDir, 'service');
}

/**
 * Build Plugin Template Context
 */
function buildPluginContext(config: PluginConfig): PluginTemplateContext {
  const nameWithoutPrefix = config.name.replace('plugin-', '');
  const parts = nameWithoutPrefix.split('-');
  const classPrefix = parts.map(p => p.charAt(0).toUpperCase() + p.slice(1)).join('');
  
  return {
    ...config,
    date: new Date().toISOString().split('T')[0],
    // [v3.2.0 Fix] groupId changed from brix.plugin to io.brix.plugin
    packageName: `io.brix.plugin.${nameWithoutPrefix.replace(/-/g, '.')}`,
    classPrefix,
    sdkVersion: SDK_VERSION,
  };
}

/**
 * Build Service Template Context
 */
function buildServiceContext(config: ServiceConfig): ServiceTemplateContext {
  // Use javaPackageName (if exists), otherwise use name
  const javaName = config.javaPackageName || config.name;
  const parts = javaName.split('-');
  const classPrefix = parts.map(p => p.charAt(0).toUpperCase() + p.slice(1)).join('');
  
  return {
    ...config,
    date: new Date().toISOString().split('T')[0],
    // [v3.2.0 Fix] packageName changed from brix.service to io.brix.service
    packageName: `io.brix.service.${javaName.replace(/-/g, '.')}`,
    classPrefix,
    springServiceName: config.fullName,
    sdkVersion: SDK_VERSION,
  };
}

/**
 * Generate Backend Plugin Modules
 */
async function generateBackendPlugin(
  context: PluginTemplateContext, 
  outputDir: string
): Promise<void> {
  // Generate parent POM
  const parentPomPath = join(outputDir, 'pom.xml');
  await renderTemplate('backend/parent-pom.xml.ejs', parentPomPath, context);
  
  // Generate Core module
  const coreDir = join(outputDir, `${context.name}-core`);
  await generatePluginCoreModule(context, coreDir);
  
  // Generate API module (if needed)
  if (context.withApi) {
    const apiDir = join(outputDir, `${context.name}-api`);
    await generatePluginApiModule(context, apiDir);
  }
}

/**
 * Generate Plugin Core Module
 */
async function generatePluginCoreModule(
  context: PluginTemplateContext,
  outputDir: string
): Promise<void> {
  await mkdir(outputDir, { recursive: true });
  
  const srcDir = join(outputDir, 'src', 'main', 'java', ...context.packageName.split('.'));
  const resourcesDir = join(outputDir, 'src', 'main', 'resources');
  
  await mkdir(srcDir, { recursive: true });
  await mkdir(resourcesDir, { recursive: true });
  
  // Generate pom.xml
  await renderTemplate('backend/core/pom.xml.ejs', join(outputDir, 'pom.xml'), context);
  
  // Generate configuration class
  const configDir = join(srcDir, 'config');
  await mkdir(configDir, { recursive: true });
  await renderTemplate('backend/core/PluginConfiguration.java.ejs', 
    join(configDir, `${context.classPrefix}PluginConfiguration.java`), context);

  // Generate architecture guard test (ArchUnit red line constraint)
  const testDir = join(outputDir, 'src', 'test', 'java', ...context.packageName.split('.'));
  await mkdir(testDir, { recursive: true });
  await renderTemplate('backend/core/ArchitectureTest.java.ejs',
    join(testDir, 'ArchitectureTest.java'), context);
  
  // Generate Flyway script directory (if needed)
  if (context.includeFlyway) {
    const migrationDir = join(resourcesDir, 'db', 'migration', context.name);
    await mkdir(migrationDir, { recursive: true });
    await renderTemplate('backend/core/V001__init.sql.ejs',
      join(migrationDir, `V${context.flywayPrefix}_001__${context.name.replace('plugin-', '')}_init.sql`), 
      context);
  }
}

/**
 * Generate Plugin API Module
 */
async function generatePluginApiModule(
  context: PluginTemplateContext,
  outputDir: string
): Promise<void> {
  await mkdir(outputDir, { recursive: true });
  
  const srcDir = join(outputDir, 'src', 'main', 'java', ...context.packageName.split('.'), 'api');
  await mkdir(srcDir, { recursive: true });
  
  // Generate pom.xml
  await renderTemplate('backend/api/pom.xml.ejs', join(outputDir, 'pom.xml'), context);
  
  // Generate API interface
  await renderTemplate('backend/api/PluginApi.java.ejs',
    join(srcDir, `${context.classPrefix}Api.java`), context);
}

/**
 * Generate Frontend Module
 * 
 * Web module uses Module Federation with rspack configuration.
 * Mobile module is published as npm package with tsup build.
 */
async function generateFrontendModule(
  context: PluginTemplateContext,
  outputDir: string,
  type: 'web' | 'mobile'
): Promise<void> {
  const moduleDir = join(outputDir, `${context.name}-${type}`);
  await mkdir(moduleDir, { recursive: true });
  
  // Generate package.json
  await renderTemplate(`frontend/${type}/package.json.ejs`, 
    join(moduleDir, 'package.json'), context);
  
  // Generate tsconfig.json
  await renderTemplate(`frontend/${type}/tsconfig.json.ejs`,
    join(moduleDir, 'tsconfig.json'), context);
  
  // Web module generates rspack.config.ts (Module Federation config)
  // Mobile module as npm package does not need rspack config
  if (type === 'web') {
    await renderTemplate(`frontend/${type}/rspack.config.ts.ejs`,
      join(moduleDir, 'rspack.config.ts'), context);
    await renderTemplate(`frontend/${type}/ui-manifest.yaml.ejs`,
      join(moduleDir, 'ui-manifest.yaml'), context);
    await renderTemplate(`frontend/${type}/eslint.config.js.ejs`,
      join(moduleDir, 'eslint.config.js'), context);
  }
  
  // Generate Dockerfile.dev (for Docker dev environment)
  await renderTemplate(`frontend/${type}/Dockerfile.dev.ejs`,
    join(moduleDir, 'Dockerfile.dev'), context);
  
  // Generate src directory structure
  const srcDir = join(moduleDir, 'src');
  await mkdir(srcDir, { recursive: true });
  
  // Generate entry file
  await renderTemplate(`frontend/${type}/index.tsx.ejs`,
    join(srcDir, 'index.tsx'), context);
  if (type === 'web' && 'withShared' in context) {
    await renderTemplate(`frontend/${type}/bootstrap.tsx.ejs`,
      join(srcDir, 'bootstrap.tsx'), context);
    await renderTemplate(`frontend/${type}/App.tsx.ejs`,
      join(srcDir, 'App.tsx'), context);
  }
  
  // Generate exposes directory (Web: Module Federation exposed component wrappers / Mobile: component exports)
  const exposesDir = join(srcDir, 'exposes');
  await mkdir(exposesDir, { recursive: true });
  await renderTemplate(`frontend/${type}/exposes/init.ts.ejs`,
    join(exposesDir, 'init.ts'), context);
  await renderTemplate(`frontend/${type}/exposes/List.tsx.ejs`,
    join(exposesDir, `${context.classPrefix}List.tsx`), context);
  await renderTemplate(`frontend/${type}/exposes/Detail.tsx.ejs`,
    join(exposesDir, `${context.classPrefix}Detail.tsx`), context);
  
  // Generate pages directory (actual page components)
  const pagesDir = join(srcDir, 'pages');
  await mkdir(pagesDir, { recursive: true });
  await renderTemplate(`frontend/${type}/pages/List.tsx.ejs`,
    join(pagesDir, `${context.classPrefix}List.tsx`), context);
  await renderTemplate(`frontend/${type}/pages/Detail.tsx.ejs`,
    join(pagesDir, `${context.classPrefix}Detail.tsx`), context);

  if (type === 'web' && 'withShared' in context) {
    const hooksDir = join(srcDir, 'hooks');
    const repositoriesDir = join(srcDir, 'repositories');
    await mkdir(hooksDir, { recursive: true });
    await mkdir(repositoriesDir, { recursive: true });
    await renderTemplate(`frontend/${type}/hooks/useModule.ts.ejs`,
      join(hooksDir, `use${context.classPrefix}.ts`), context);
    await renderTemplate(`frontend/${type}/repositories/Repository.ts.ejs`,
      join(repositoriesDir, `${context.classPrefix}Repository.ts`), context);
    await renderTemplate(`frontend/${type}/repositories/index.ts.ejs`,
      join(repositoriesDir, 'index.ts'), context);
  }
  
  // Generate i18n directory (internationalization config)
  const i18nDir = join(srcDir, 'i18n');
  await mkdir(i18nDir, { recursive: true });
  await renderTemplate(`frontend/${type}/i18n/index.ts.ejs`,
    join(i18nDir, 'index.ts'), context);
  
  // Generate public directory
  const publicDir = join(moduleDir, 'public');
  await mkdir(publicDir, { recursive: true });
}

/**
 * Generate Service Files
 */
async function generateServiceFiles(
  context: ServiceTemplateContext,
  outputDir: string
): Promise<void> {
  const srcDir = join(outputDir, 'src', 'main', 'java', ...context.packageName.split('.'));
  const resourcesDir = join(outputDir, 'src', 'main', 'resources');
  
  await mkdir(srcDir, { recursive: true });
  await mkdir(resourcesDir, { recursive: true });
  
  // Generate pom.xml
  await renderTemplate('service/pom.xml.ejs', join(outputDir, 'pom.xml'), context);
  
  // Generate Application.java
  await renderTemplate('service/Application.java.ejs',
    join(srcDir, `${context.classPrefix}Application.java`), context);
  
  // Generate application.yml
  await renderTemplate('service/application.yml.ejs',
    join(resourcesDir, 'application.yml'), context);
  
  // Generate Docker config (if needed)
  if (context.withDocker) {
    await renderTemplate('service/Dockerfile.ejs',
      join(outputDir, 'Dockerfile'), context);
    await renderTemplate('service/docker-compose.yml.ejs',
      join(outputDir, 'docker-compose.yml'), context);
  }
  
  // Generate Kubernetes config (if needed)
  if (context.withK8s) {
    const k8sDir = join(outputDir, 'k8s');
    await mkdir(k8sDir, { recursive: true });
    await renderTemplate('service/k8s/deployment.yml.ejs',
      join(k8sDir, 'deployment.yml'), context);
    await renderTemplate('service/k8s/service.yml.ejs',
      join(k8sDir, 'service.yml'), context);
  }
}

/**
 * Generate Common Files
 */
async function generateCommonFiles(
  context: PluginTemplateContext | ServiceTemplateContext | AppTemplateContext,
  outputDir: string,
  type: 'plugin' | 'service' | 'app'
): Promise<void> {
  // Generate README.md
  await renderTemplate(`common/README-${type}.md.ejs`,
    join(outputDir, 'README.md'), context);
  
  // Generate .gitignore
  await renderTemplate('common/.gitignore.ejs',
    join(outputDir, '.gitignore'), context);
}

/**
 * Render Template File
 */
async function renderTemplate(
  templatePath: string,
  outputPath: string,
  context: Record<string, unknown>
): Promise<void> {
  const fullTemplatePath = join(TEMPLATES_DIR, templatePath);
  
  try {
    // Check if template exists
    await stat(fullTemplatePath);
    
    const template = await readFile(fullTemplatePath, 'utf-8');
    const content = ejs.render(template, context);
    
    await mkdir(dirname(outputPath), { recursive: true });
    await writeFile(outputPath, content, 'utf-8');
  } catch (error) {
    throw new Error(`Template rendering failed for ${templatePath}: ${(error as Error).message}`);
  }
}

// =====================================================
// v3.0 Business Application Generator (App)
// =====================================================

/**
 * Generate Business Application Skeleton.
 *
 * Runtime Shell v3.0.10 Phase 0 freezes this legacy template entry before any
 * filesystem writes. The retained implementation body documents the former
 * rendering path for migration inventory only.
 * 
 * @param config Application configuration
 */
export async function generateApp(config: AppConfig): Promise<void> {
  assertLegacyTemplateGenerationFrozen(`app ${config.fullName}`);

  const context = buildAppContext(config);
  const outputDir = join(config.outputDir, config.fullName);
  
  // Create root directory
  await mkdir(outputDir, { recursive: true });
  
  // Generate parent POM
  await renderTemplate('backend/parent-pom.xml.ejs', join(outputDir, 'pom.xml'), context);
  
  // Generate module-manifest.yaml (v3.0 core configuration file)
  await renderTemplate('backend/module-manifest.yaml.ejs', 
    join(outputDir, 'module-manifest.yaml'), context);
  
  // Generate API module (if needed)
  if (config.withApi) {
    await generateAppApiModule(context, outputDir);
  }
  
  // Generate Core module (if needed)
  if (config.withCore) {
    await generateAppCoreModule(context, outputDir);
  }
  
  // Generate Server module (v3.0.4 new: REST Controller + AutoConfiguration)
  if (config.withServer) {
    await generateAppServerModule(context, outputDir);
  }
  
  // Generate Shared module (v3.0.4 new: frontend-backend shared types + orval code generation)
  if (config.withShared) {
    await generateAppSharedModule(context, outputDir);
  }
  
  // Generate UI Web module (if needed - renamed from UI module)
  if (config.withUiWeb || config.withUi) {
    await generateAppUiWebModule(context, outputDir);
  }
  
  // Generate UI Mobile module (v3.0.4 new: React Native)
  if (config.withUiMobile) {
    await generateAppUiMobileModule(context, outputDir);
  }
  
  // Generate App module (if needed, standalone runnable startup module)
  if (config.withApp) {
    await generateAppAppModule(context, outputDir);
  }
  
  // Generate common files
  await generateCommonFiles(context, outputDir, 'app');
  
  // Generate CI configuration files (GitHub Actions)
  await generateCIFiles(context, outputDir);
}

/**
 * Build Business Application Template Context
 * 
 * v3.0.4 Enhancement: Supports NPM package name generation for server, shared, ui-web, ui-mobile module types
 * 
 * @param config Application configuration
 * @returns AppTemplateContext Template context
 */
function buildAppContext(config: AppConfig): AppTemplateContext {
  // Convert from kebab-case to PascalCase
  const parts = config.name.split('-');
  const classPrefix = parts.map(p => p.charAt(0).toUpperCase() + p.slice(1)).join('');
  
  // Build Java package name: io.brix.app.{name} (hyphens replaced with dots)
  const packageName = `io.brix.app.${config.name.replace(/-/g, '.')}`;
  
  // Build package path (for directory structure)
  const packagePath = packageName.replace(/\./g, '/');
  
  // NPM package names (three frontend modules)
  const npmPackageName = `@brix-sdk/${config.name}-ui-web`;
  const npmPackageNameMobile = `@brix-sdk/${config.name}-ui-mobile`;
  const npmPackageNameShared = `@brix-sdk/${config.name}-shared`;
  
  return {
    ...config,
    date: new Date().toISOString().split('T')[0],
    packageName,
    packagePath,
    classPrefix,
    npmPackageName,
    npmPackageNameMobile,
    npmPackageNameShared,
    sdkVersion: SDK_VERSION,
  };
}

/**
 * Generate API Module
 * 
 * API module contains:
 * - DTO (Data Transfer Objects)
 * - Event (Domain event definitions)
 * - Request (Request objects)
 * 
 * @param context Template context
 * @param outputDir Output directory
 */
async function generateAppApiModule(
  context: AppTemplateContext,
  outputDir: string
): Promise<void> {
  const moduleDir = join(outputDir, `${context.name}-api`);
  const srcDir = join(moduleDir, 'src', 'main', 'java', ...context.packageName.split('.'), 'api');
  
  await mkdir(srcDir, { recursive: true });
  
  // Generate pom.xml
  await renderTemplate('backend/api/pom.xml.ejs', join(moduleDir, 'pom.xml'), context);
  
  // Create subdirectory structure
  const dtoDir = join(srcDir, 'dto');
  const eventDir = join(srcDir, 'event');
  const requestDir = join(srcDir, 'request');
  
  await mkdir(dtoDir, { recursive: true });
  await mkdir(eventDir, { recursive: true });
  await mkdir(requestDir, { recursive: true });
  
  // Generate example DTO
  await renderTemplate('backend/api/ExampleDTO.java.ejs', 
    join(dtoDir, `${context.classPrefix}DTO.java`), context);
  
  // Generate example Event (domain event)
  await renderTemplate('backend/api/ExampleEvent.java.ejs', 
    join(eventDir, `${context.classPrefix}CreatedEvent.java`), context);
  
  // Generate example Request
  await renderTemplate('backend/api/ExampleRequest.java.ejs', 
    join(requestDir, `Create${context.classPrefix}Request.java`), context);
}

/**
 * Generate Core Module
 * 
 * Core module contains:
 * - Entity (Entities)
 * - Repository (Repositories)
 * - Service (Services)
 * - Handler (Event handlers)
 * 
 * [IMPORTANT] Core module only depends on RuntimeContext, not directly on infrastructure like Kafka/Redis
 * 
 * @param context Template context
 * @param outputDir Output directory
 */
async function generateAppCoreModule(
  context: AppTemplateContext,
  outputDir: string
): Promise<void> {
  const moduleDir = join(outputDir, `${context.name}-core`);
  const srcDir = join(moduleDir, 'src', 'main', 'java', ...context.packageName.split('.'), 'core');
  const resourcesDir = join(moduleDir, 'src', 'main', 'resources');
  
  await mkdir(srcDir, { recursive: true });
  await mkdir(resourcesDir, { recursive: true });
  
  // Generate pom.xml
  await renderTemplate('backend/core/pom.xml.ejs', join(moduleDir, 'pom.xml'), context);
  
  // Create subdirectory structure
  const entityDir = join(srcDir, 'entity');
  const repositoryDir = join(srcDir, 'repository');
  const serviceDir = join(srcDir, 'service');
  const handlerDir = join(srcDir, 'handler');
  const configDir = join(srcDir, 'config');
  
  await mkdir(entityDir, { recursive: true });
  await mkdir(repositoryDir, { recursive: true });
  await mkdir(serviceDir, { recursive: true });
  await mkdir(handlerDir, { recursive: true });
  await mkdir(configDir, { recursive: true });
  
  // Generate configuration class
  await renderTemplate('backend/core/ModuleConfiguration.java.ejs',
    join(configDir, `${context.classPrefix}ModuleConfiguration.java`), context);
  
  // Generate example Entity
  await renderTemplate('backend/core/ExampleEntity.java.ejs',
    join(entityDir, `${context.classPrefix}Entity.java`), context);
  
  // Generate example Repository
  await renderTemplate('backend/core/ExampleRepository.java.ejs',
    join(repositoryDir, `${context.classPrefix}Repository.java`), context);
  
  // Generate example Service (core: uses RuntimeContext)
  await renderTemplate('backend/core/ExampleService.java.ejs',
    join(serviceDir, `${context.classPrefix}Service.java`), context);
  
  // Generate example EventHandler
  await renderTemplate('backend/core/ExampleEventHandler.java.ejs',
    join(handlerDir, `${context.classPrefix}EventHandler.java`), context);
  
  // Generate Flyway migration script directory
  const migrationDir = join(resourcesDir, 'db', 'migration', context.fullName);
  await mkdir(migrationDir, { recursive: true });
  await renderTemplate('backend/core/V001__init.sql.ejs',
    join(migrationDir, `V001__${context.name}_init.sql`), context);

  // Generate architecture guard test (ArchUnit red line constraint)
  const testDir = join(moduleDir, 'src', 'test', 'java', ...context.packageName.split('.'));
  await mkdir(testDir, { recursive: true });
  await renderTemplate('backend/core/ArchitectureTest.java.ejs',
    join(testDir, 'ArchitectureTest.java'), context);
}

/**
 * Generate UI Web Module (v3.0.4 Renamed: Originally UI Module)
 * 
 * UI Web module uses Module Federation architecture:
 * - Served as remote module for dynamic loading by host application
 * - Uses @runtime/ui-sdk to obtain UI capabilities
 * - Uses rspack for building
 * - Added repositories directory (MVVM data access layer)
 * 
 * @param context Template context
 * @param outputDir Output directory
 */
async function generateAppUiWebModule(
  context: AppTemplateContext,
  outputDir: string
): Promise<void> {
  const moduleDir = join(outputDir, `${context.name}-ui-web`);
  const srcDir = join(moduleDir, 'src');
  const publicDir = join(moduleDir, 'public');
  
  await mkdir(srcDir, { recursive: true });
  await mkdir(publicDir, { recursive: true });
  
  // Generate package.json
  await renderTemplate('frontend/web/package.json.ejs', join(moduleDir, 'package.json'), context);
  
  // Generate tsconfig.json
  await renderTemplate('frontend/web/tsconfig.json.ejs', join(moduleDir, 'tsconfig.json'), context);
  
  // Generate rspack.config.ts (Module Federation config)
  await renderTemplate('frontend/web/rspack.config.ts.ejs', join(moduleDir, 'rspack.config.ts'), context);
  
  // Generate ui-manifest.yaml (UI module declaration)
  await renderTemplate('frontend/web/ui-manifest.yaml.ejs', join(moduleDir, 'ui-manifest.yaml'), context);

  // Generate eslint.config.js (architecture guard rules)
  await renderTemplate('frontend/web/eslint.config.js.ejs', join(moduleDir, 'eslint.config.js'), context);
  
  // Generate public/index.html
  await renderTemplate('frontend/web/index.html.ejs', join(publicDir, 'index.html'), context);
  
  // Generate entry files
  await renderTemplate('frontend/web/index.tsx.ejs', join(srcDir, 'index.tsx'), context);
  await renderTemplate('frontend/web/bootstrap.tsx.ejs', join(srcDir, 'bootstrap.tsx'), context);
  await renderTemplate('frontend/web/App.tsx.ejs', join(srcDir, 'App.tsx'), context);
  
  // Create component directories
  const componentsDir = join(srcDir, 'components');
  const pagesDir = join(srcDir, 'pages');
  const hooksDir = join(srcDir, 'hooks');
  const repositoriesDir = join(srcDir, 'repositories');
  
  await mkdir(componentsDir, { recursive: true });
  await mkdir(pagesDir, { recursive: true });
  await mkdir(hooksDir, { recursive: true });
  await mkdir(repositoriesDir, { recursive: true });
  
  // Generate example pages
  await renderTemplate('frontend/web/pages/List.tsx.ejs',
    join(pagesDir, `${context.classPrefix}List.tsx`), context);
  await renderTemplate('frontend/web/pages/Detail.tsx.ejs',
    join(pagesDir, `${context.classPrefix}Detail.tsx`), context);
  
  // Generate example Hook (uses UIRuntimeContext)
  await renderTemplate('frontend/web/hooks/useModule.ts.ejs',
    join(hooksDir, `use${context.classPrefix}.ts`), context);
    
  // Generate Repository (v3.0.4 new: MVVM data access layer)
  await renderTemplate('frontend/web/repositories/Repository.ts.ejs',
    join(repositoriesDir, `${context.classPrefix}Repository.ts`), context);
  await renderTemplate('frontend/web/repositories/index.ts.ejs',
    join(repositoriesDir, 'index.ts'), context);
}

/**
 * Generate Server Module (v3.0.4 New)
 * 
 * Server module follows the "Ultra-thin Host Layer" principle:
 * - REST Controller (only exposes endpoints, no business logic)
 * - AutoConfiguration (Spring Boot auto-configuration)
 * - Properties (configuration property classes)
 * - OpenAPI annotations (@Tag, @Operation, @ApiResponse)
 * 
 * @param context Template context
 * @param outputDir Output directory
 */
async function generateAppServerModule(
  context: AppTemplateContext,
  outputDir: string
): Promise<void> {
  const moduleDir = join(outputDir, `${context.name}-server`);
  const srcDir = join(moduleDir, 'src', 'main', 'java', ...context.packageName.split('.'), 'server');
  const resourcesDir = join(moduleDir, 'src', 'main', 'resources');
  
  await mkdir(srcDir, { recursive: true });
  await mkdir(resourcesDir, { recursive: true });
  
  // Create subdirectory structure
  const controllerDir = join(srcDir, 'controller');
  const configDir = join(srcDir, 'config');
  const importsDir = join(moduleDir, 'src', 'main', 'resources', 'META-INF', 'spring');
  
  await mkdir(controllerDir, { recursive: true });
  await mkdir(configDir, { recursive: true });
  await mkdir(importsDir, { recursive: true });
  
  // Generate pom.xml (includes springdoc-openapi dependency)
  await renderTemplate('backend/server/pom.xml.ejs', join(moduleDir, 'pom.xml'), context);
  
  // Generate REST Controller (OpenAPI annotations)
  await renderTemplate('backend/server/ExampleController.java.ejs',
    join(controllerDir, `${context.classPrefix}Controller.java`), context);
  
  // Generate AutoConfiguration (Spring Boot auto-configuration)
  await renderTemplate('backend/server/AutoConfiguration.java.ejs',
    join(configDir, `${context.classPrefix}ServerAutoConfiguration.java`), context);
  
  // Generate Properties (configuration properties)
  await renderTemplate('backend/server/Properties.java.ejs',
    join(configDir, `${context.classPrefix}ServerProperties.java`), context);

  await renderTemplate('backend/server/AutoConfiguration.imports.ejs',
    join(importsDir, 'org.springframework.boot.autoconfigure.AutoConfiguration.imports'), context);
}

/**
 * Generate Shared Module (v3.0.4 New)
 * 
 * Shared module for frontend-backend type sharing:
 * - types.ts (business type definitions, corresponding to backend DTOs)
 * - events.ts (event definitions)
 * - constants.ts (constant definitions)
 * - http-client.ts (HttpCapability adapter)
 * - orval.config.ts (OpenAPI code generation config)
 * - tsup.config.ts (build config)
 * 
 * @param context Template context
 * @param outputDir Output directory
 */
async function generateAppSharedModule(
  context: AppTemplateContext,
  outputDir: string
): Promise<void> {
  const moduleDir = join(outputDir, `${context.name}-shared`);
  const srcDir = join(moduleDir, 'src');
  const generatedDir = join(srcDir, 'generated');
  
  await mkdir(srcDir, { recursive: true });
  await mkdir(generatedDir, { recursive: true });
  
  // Generate package.json
  await renderTemplate('backend/shared/package.json.ejs', join(moduleDir, 'package.json'), context);
  
  // Generate tsconfig.json
  await renderTemplate('backend/shared/tsconfig.json.ejs', join(moduleDir, 'tsconfig.json'), context);
  
  // Generate tsup.config.ts (build config)
  await renderTemplate('backend/shared/tsup.config.ts.ejs', join(moduleDir, 'tsup.config.ts'), context);
  
  // Generate orval.config.ts (OpenAPI code generation config)
  await renderTemplate('backend/shared/orval.config.ts.ejs', join(moduleDir, 'orval.config.ts'), context);
  
  // Generate http-client.ts (HttpCapability adapter)
  await renderTemplate('backend/shared/src/http-client.ts.ejs', join(srcDir, 'http-client.ts'), context);
  
  // Generate business type definition files
  await renderTemplate('backend/shared/src/types.ts.ejs', join(srcDir, 'types.ts'), context);
  await renderTemplate('backend/shared/src/events.ts.ejs', join(srcDir, 'events.ts'), context);
  await renderTemplate('backend/shared/src/constants.ts.ejs', join(srcDir, 'constants.ts'), context);
  
  // Generate entry file
  await renderTemplate('backend/shared/src/index.ts.ejs', join(srcDir, 'index.ts'), context);
  
  // Create .gitkeep to keep generated directory
  await writeFile(join(generatedDir, '.gitkeep'), '', 'utf-8');
}

/**
 * Generate UI Mobile Module (v3.0.4 New)
 * 
 * UI Mobile module uses React Native architecture:
 * - Follows MVVM layering (pages/hooks/repositories)
 * - Uses HttpCapability for HTTP requests
 * - Shares shared module types with ui-web module
 * 
 * @param context Template context
 * @param outputDir Output directory
 */
async function generateAppUiMobileModule(
  context: AppTemplateContext,
  outputDir: string
): Promise<void> {
  const moduleDir = join(outputDir, `${context.name}-ui-mobile`);
  const srcDir = join(moduleDir, 'src');
  
  await mkdir(srcDir, { recursive: true });
  
  // Generate package.json
  await renderTemplate('app/ui-mobile/package.json.ejs', join(moduleDir, 'package.json'), context);
  
  // Generate tsconfig.json
  await renderTemplate('app/ui-mobile/tsconfig.json.ejs', join(moduleDir, 'tsconfig.json'), context);
  
  // Generate ui-manifest.yaml (Mobile UI module declaration)
  await renderTemplate('app/ui-mobile/ui-manifest.yaml.ejs', join(moduleDir, 'ui-manifest.yaml'), context);

  // Generate eslint.config.js (architecture guard rules)
  await renderTemplate('app/ui-mobile/eslint.config.js.ejs', join(moduleDir, 'eslint.config.js'), context);
  
  // Generate entry file
  await renderTemplate('app/ui-mobile/index.ts.ejs', join(srcDir, 'index.ts'), context);
  
  // Create MVVM directory structure
  const pagesDir = join(srcDir, 'pages');
  const hooksDir = join(srcDir, 'hooks');
  const repositoriesDir = join(srcDir, 'repositories');
  const componentsDir = join(srcDir, 'components');
  
  await mkdir(pagesDir, { recursive: true });
  await mkdir(hooksDir, { recursive: true });
  await mkdir(repositoriesDir, { recursive: true });
  await mkdir(componentsDir, { recursive: true });
  
  // Generate example pages (React Native)
  await renderTemplate('app/ui-mobile/src/pages/List.tsx.ejs',
    join(pagesDir, `${context.classPrefix}List.tsx`), context);
  await renderTemplate('app/ui-mobile/src/pages/Detail.tsx.ejs',
    join(pagesDir, `${context.classPrefix}Detail.tsx`), context);
  
  // Generate example Hook
  await renderTemplate('app/ui-mobile/src/hooks/useModule.ts.ejs',
    join(hooksDir, `use${context.classPrefix}.ts`), context);
  
  // Generate Repository
  await renderTemplate('app/ui-mobile/src/repositories/Repository.ts.ejs',
    join(repositoriesDir, `${context.classPrefix}Repository.ts`), context);
}

/**
 * Generate CI Configuration Files (v3.0.4 New)
 * 
 * Generate GitHub Actions workflows:
 * - architecture-guard.yml (architecture guard check)
 * 
 * @param context Template context
 * @param outputDir Output directory
 */
async function generateCIFiles(
  context: AppTemplateContext,
  outputDir: string
): Promise<void> {
  const workflowsDir = join(outputDir, '.github', 'workflows');
  
  await mkdir(workflowsDir, { recursive: true });
  
  // Generate architecture guard CI config
  await renderTemplate('common/.github/workflows/architecture-guard.yml.ejs',
    join(workflowsDir, 'architecture-guard.yml'), context);
}

/**
 * Generate App Module (Standalone Runnable)
 * 
 * App module is a standalone runnable Spring Boot application:
 * - For standalone deployment scenarios
 * - Contains Application startup class
 * - Contains application.yml configuration
 * 
 * @param context Template context
 * @param outputDir Output directory
 */
async function generateAppAppModule(
  context: AppTemplateContext,
  outputDir: string
): Promise<void> {
  const moduleDir = join(outputDir, `${context.name}-app`);
  const srcDir = join(moduleDir, 'src', 'main', 'java', ...context.packageName.split('.'), 'app');
  const resourcesDir = join(moduleDir, 'src', 'main', 'resources');
  
  await mkdir(srcDir, { recursive: true });
  await mkdir(resourcesDir, { recursive: true });
  
  // Generate pom.xml
  await renderTemplate('backend/app/pom.xml.ejs', join(moduleDir, 'pom.xml'), context);
  
  // Generate Application.java
  await renderTemplate('backend/app/Application.java.ejs',
    join(srcDir, `${context.classPrefix}Application.java`), context);
  
  // Generate application.yml
  await renderTemplate('backend/app/application.yml.ejs',
    join(resourcesDir, 'application.yml'), context);
  
  // Generate Docker config (if needed)
  if (context.withDocker) {
    await renderTemplate('backend/app/Dockerfile.ejs', join(moduleDir, 'Dockerfile'), context);
    await renderTemplate('backend/app/docker-compose.yml.ejs', 
      join(moduleDir, 'docker-compose.yml'), context);
  }
}
