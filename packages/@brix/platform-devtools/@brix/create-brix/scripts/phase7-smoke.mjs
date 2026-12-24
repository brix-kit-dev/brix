import { mkdtemp, readFile, readdir, rm } from 'node:fs/promises';
import { dirname, join, relative } from 'node:path';
import { tmpdir } from 'node:os';
import { spawnSync } from 'node:child_process';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import assert from 'node:assert/strict';
import { createDefaultGovernedScaffoldConfig, generateGovernedScaffold } from '../dist/index.js';

const kinds = ['plugin', 'operational', 'ui'];
const forbidden = [
  /module-manifest\.ya?ml/,
  /startup-order|startupOrder/,
  /@RestController|@RequestMapping|@Controller\b/,
  /ComponentScan|EnableJpaRepositories|EntityScan/,
  /KafkaTemplate|KafkaProducer|RabbitTemplate/,
  /DataSource|JdbcTemplate|EntityManager/,
  /fetch\s*\(|axios\b/,
  /@mui\/material|@mui\/icons-material|antd\b|element-plus|sx\s*=/,
  /\bTODO\b|\bFIXME\b|\bplaceholder\b|\bfake\b|\bmock\b/i,
  /migration[- ](plan|inventory)/i,
];

const require = createRequire(import.meta.url);
const { Linter } = require('eslint');
const architecture = require('@brix-sdk/eslint-config-architecture');

const root = await mkdtemp(join(tmpdir(), 'brix-phase7-'));

try {
  await checkCommandLine(join(root, 'command-line'));
  for (const kind of kinds) {
    const config = createDefaultGovernedScaffoldConfig(kind, `phase7-${kind}`, root);
    config.displayName = `Phase7 ${kind}`;
    config.owner = 'architecture-governance';
    await generateGovernedScaffold(config);
  }

  const files = await listFiles(root);
  assert(files.some((file) => file.endsWith('META-INF/brix/plugin-manifest.yaml')));
  assert(files.some((file) => file.endsWith('META-INF/brix/platform-operational.yaml')));
  assert(files.some((file) => file.endsWith('ui-manifest.yaml')));
  // The directory data.migrationLocation names is there: a host does not start without it (convergence list 45s-2).
  assert(files.some((file) =>
    file.includes('app-phase7-plugin-server/src/main/resources/db/migration/app-phase7-plugin/')),
    'the plugin has its migration directory');

  for (const file of files) {
    const content = await readFile(file, 'utf-8');
    const rel = relative(root, file);
    for (const pattern of forbidden) {
      assert(!pattern.test(`${rel}\n${content}`), `${rel} matched ${pattern}`);
    }
  }

  // The UI module lints with the platform's UI preset (standard-link queue item 19, 19e, D167): it ships the
  // configuration, a lint script and the dependencies, and its generated sources pass the preset as they are.
  const uiDir = dirname(files.find((file) => file.endsWith('ui-manifest.yaml')));
  const uiManifest = JSON.parse(await readFile(join(uiDir, 'package.json'), 'utf-8'));
  assert.equal(uiManifest.scripts?.lint, 'eslint src', 'the UI module has a lint script');
  assert(uiManifest.devDependencies?.['@brix-sdk/eslint-config-architecture'], 'the UI module depends on the rule package');
  assert(uiManifest.devDependencies?.eslint, 'the UI module depends on ESLint');
  assert((await readFile(join(uiDir, 'eslint.config.js'), 'utf-8')).includes('...architecture.configs.ui'),
    'the UI module lints with the UI preset');
  const linter = new Linter({ configType: 'flat' });
  const uiSources = files.filter((file) => file.startsWith(join(uiDir, 'src')) && /\.(ts|tsx)$/.test(file));
  assert(uiSources.length > 0, 'the UI module has sources');
  for (const file of uiSources) {
    const problems = linter
      .verify(await readFile(file, 'utf-8'), architecture.configs.ui, { filename: relative(uiDir, file) })
      .filter((message) => message.fatal || message.severity === 2);
    assert.equal(problems.length, 0, `${relative(root, file)}: ${problems
      .map((m) => `${m.line}:${m.column} ${m.ruleId ?? 'parse'} ${m.message}`).join('; ')}`);
  }

  // Values reach each file as they are: XML escapes them, YAML, JSON, Java, TypeScript and Markdown do not.
  const manifest = await readFile(files.find((file) => file.endsWith('META-INF/brix/plugin-manifest.yaml')), 'utf-8');
  assert(manifest.includes('supportedRange: ">=3.2.0 <4.0.0"'), 'the runtime range is written unescaped');
  for (const file of files.filter((file) => !file.endsWith('.xml'))) {
    const content = await readFile(file, 'utf-8');
    assert(!/&(gt|lt|amp|quot|#39);/.test(content), `${relative(root, file)} holds an HTML entity`);
  }
  // The generated poms name the SDK and the runtime by their real coordinates.
  for (const file of files.filter((file) => file.endsWith('pom.xml'))) {
    const content = await readFile(file, 'utf-8');
    assert(!content.includes('<groupId>io.runtime</groupId>'), `${relative(root, file)} names the io.runtime group`);
  }
  // A plugin's api module locks its contracts from the start (standard-link plan queue item 3, D115): its test pins
  // every schema version the module ships, with the runtime's contract generator.
  const lockTest = files.find((file) => file.endsWith('-api/src/test/java/io/brix/app/phase7/plugin/api/ContractSourcesTest.java'));
  assert(lockTest, 'the plugin api module has a ContractSourcesTest');
  assert((await readFile(lockTest, 'utf-8')).includes('ContractSources.verify(Path.of(""), "io.brix.app.phase7.plugin.api");'),
    'the lock test verifies the api module with the package of its generated types');
  const apiPom = await readFile(files.find((file) => file.endsWith('phase7-plugin-api/pom.xml')), 'utf-8');
  assert(/<artifactId>runtime-contract-generator<\/artifactId>\s*<version>3\.2\.0<\/version>\s*<scope>test<\/scope>/.test(apiPom),
    'the api module runs the lock with the contract generator of the runtime it compiles against');
  // Each backend module of a plugin runs the guard's plugin rules on its own classes (standard-link queue item 22, 22b,
  // D182): its ArchitectureTest reads the module's target/classes, the guard comes at test scope in the version of the
  // runtime the plugin compiles against, and the parent takes JUnit from the BOM of the version the platform builds with.
  for (const kind of ['api', 'core', 'server']) {
    const guardTest = files.find((file) =>
      file.endsWith(`-${kind}/src/test/java/io/brix/app/phase7/plugin/${kind}/ArchitectureTest.java`));
    assert(guardTest, `the plugin ${kind} module has an ArchitectureTest`);
    const source = await readFile(guardTest, 'utf-8');
    assert(source.includes(`package io.brix.app.phase7.plugin.${kind};`), `the ${kind} ArchitectureTest is in the module's package`);
    assert(source.includes('@AnalyzeClasses(locations = ModuleClasses.class)'),
      `the ${kind} ArchitectureTest reads the module's own classes`);
    // The api module runs the plugin api profile, the plugin profile and the rules of a published contract (standard-link
    // queue item 24, 24d, D192).
    const profile = kind === 'api' ? 'BrixArchitectureRules.pluginApiProfile()' : 'BrixArchitectureRules.pluginProfile()';
    assert(source.includes(profile), `the ${kind} ArchitectureTest runs ${profile}`);
    const modulePom = await readFile(files.find((file) => file.endsWith(`phase7-plugin-${kind}/pom.xml`)), 'utf-8');
    assert(/<artifactId>architecture-guard<\/artifactId>\s*<version>3\.2\.0<\/version>\s*<scope>test<\/scope>/.test(modulePom),
      `the ${kind} module has the guard of the runtime it compiles against, at test scope`);
  }
  const parentPom = await readFile(files.find((file) => file.endsWith('app-phase7-plugin/pom.xml')), 'utf-8');
  assert(/<artifactId>junit-bom<\/artifactId>\s*<version>6\.0\.3<\/version>\s*<type>pom<\/type>\s*<scope>import<\/scope>/
    .test(parentPom), 'the plugin parent takes JUnit from the BOM of the version the platform builds with');
  // The operational module runs the guard's rules for operational modules on its own classes (standard-link queue item
  // 22, 22c, D183), with the guard at test scope in the runtime's version and JUnit from the platform's BOM.
  const operationalTest = files.find((file) => file.endsWith(
    'platform-phase7-operational/src/test/java/io/brix/platform/phase7/operational/operational/ArchitectureTest.java'));
  assert(operationalTest, 'the operational module has an ArchitectureTest');
  const operationalSource = await readFile(operationalTest, 'utf-8');
  assert(operationalSource.includes('@AnalyzeClasses(locations = ModuleClasses.class)'),
    "the operational ArchitectureTest reads the module's own classes");
  assert(operationalSource.includes('BrixArchitectureRules.operationalProfile()'),
    'the operational ArchitectureTest runs the operational profile');
  const operationalPom = await readFile(files.find((file) => file.endsWith('platform-phase7-operational/pom.xml')), 'utf-8');
  assert(/<artifactId>architecture-guard<\/artifactId>\s*<version>3\.2\.0<\/version>\s*<scope>test<\/scope>/.test(operationalPom),
    'the operational module has the guard of the runtime it compiles against, at test scope');
  assert(/<artifactId>junit-bom<\/artifactId>\s*<version>6\.0\.3<\/version>\s*<type>pom<\/type>\s*<scope>import<\/scope>/
    .test(operationalPom), 'the operational module takes JUnit from the BOM of the version the platform builds with');
  // Free text that would break or change a generated file is refused.
  const unsafe = createDefaultGovernedScaffoldConfig('plugin', 'phase7-unsafe', join(root, 'unsafe'));
  unsafe.displayName = 'Orders: "v2"';
  await assert.rejects(generateGovernedScaffold(unsafe), /displayName may hold/);
  await checkVersionsAndRanges(join(root, 'versions'));
  const named = createDefaultGovernedScaffoldConfig('plugin', 'phase7-named', join(root, 'named'));
  named.displayName = '订单 Orders (v2)';
  await generateGovernedScaffold(named);
} finally {
  await rm(root, { recursive: true, force: true });
}

/**
 * The command line offers the kinds there are templates for, and the package ships no other template (convergence list
 * 45x-3, D370): four commands that only failed, and 131 templates nothing rendered, had stayed beside them.
 */
async function checkCommandLine(outputDir) {
  const run = (...args) => spawnSync(process.execPath,
    [fileURLToPath(new URL('../dist/cli.js', import.meta.url)), ...args], { encoding: 'utf-8' });
  const commands = run('--help').stdout.split('Commands:')[1].matchAll(/^ {2}([a-z]\S*)/gm);
  assert.deepEqual([...commands].map((match) => match[1]), ['phase7', 'help'], 'the commands of create-brix');
  const templates = new URL('../templates/', import.meta.url);
  assert.deepEqual(await readdir(templates), ['governed'], 'the directories of templates');
  assert.deepEqual((await readdir(new URL('governed/', templates))).sort(), ['common', ...kinds].sort(),
    'the directories of governed templates');
  for (const kind of kinds) {
    const created = run('phase7', kind, 'orders', '--output-dir', outputDir);
    assert.equal(created.status, 0, `create-brix phase7 ${kind} orders: ${created.stderr}`);
  }
  assert.deepEqual((await readdir(outputDir)).sort(), ['app-orders', 'orders-ui-web', 'platform-orders'],
    'the modules create-brix wrote');
  assert.equal(run('phase7', 'service', 'orders', '--output-dir', outputDir).status, 1, 'another kind is refused');
}

/**
 * The scaffold takes a version and a range where the runtime takes them (root BRX-RS-CAP-007 to CAP-010; standard-link
 * plan D301): the official vectors, which test the manifests' JSON Schemas and the runtime's parser too.
 */
async function checkVersionsAndRanges(outputDir) {
  const { versions, ranges } = JSON.parse(
    await readFile(new URL('../../../schemas/brix-range.v1.vectors.json', import.meta.url), 'utf-8'));
  const generate = (change) => generateGovernedScaffold(
    Object.assign(createDefaultGovernedScaffoldConfig('ui', 'phase7-versions', outputDir), change));
  const refused = (change, expected) =>
    assert.rejects(generate(change), expected, `${JSON.stringify(change)} is refused with ${expected}`);

  for (const version of versions.valid) {
    await generate({ version, runtimeVersion: version, runtimeRange: version });
  }
  for (const version of versions.malformed) {
    await refused({ version }, /scaffold version: .* is no version/s);
    await refused({ runtimeVersion: version }, /runtimeVersion: .* is no version/s);
  }
  for (let index = 1; index < versions.ascending.length; index++) {
    const [lower, upper] = versions.ascending.slice(index - 1, index + 1);
    await generate({ runtimeVersion: lower, runtimeRange: `>=${lower} <${upper}` });
    await refused({ runtimeVersion: lower, runtimeRange: `>=${upper} <${lower}` }, /No version fits/);
  }
  for (const { range, contains, excludes } of ranges.valid) {
    for (const runtimeVersion of contains) {
      await generate({ runtimeVersion, runtimeRange: range });
    }
    for (const runtimeVersion of excludes) {
      await refused({ runtimeVersion, runtimeRange: range }, /does not hold runtimeVersion/);
    }
  }
  for (const runtimeRange of ranges.malformed) {
    await refused({ runtimeRange }, /runtimeRange: .* is no Brix Range v1/s);
  }
  for (const runtimeRange of ranges.empty) {
    await refused({ runtimeRange }, /runtimeRange: No version fits/);
  }
}

async function listFiles(dir) {
  const result = [];
  const entries = await readdir(dir, { withFileTypes: true });
  for (const entry of entries) {
    const fullPath = join(dir, entry.name);
    if (entry.isDirectory()) {
      result.push(...await listFiles(fullPath));
    } else {
      result.push(fullPath);
    }
  }
  return result;
}
