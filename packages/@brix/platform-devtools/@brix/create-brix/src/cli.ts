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
 * @file cli.ts
 * @description The create-brix command line
 * @module @brix-sdk/create-brix
 */

import { Command } from 'commander';
import chalk from 'chalk';
import ora from 'ora';
import { readFileSync } from 'fs';
import { fileURLToPath } from 'url';
import { dirname, join } from 'path';
import { createDefaultGovernedScaffoldConfig, generateGovernedScaffold } from './generator.js';
import type { GovernedScaffoldKind } from './types.js';

const KINDS: readonly GovernedScaffoldKind[] = ['plugin', 'operational', 'ui'];
const packageJson = JSON.parse(
  readFileSync(join(dirname(fileURLToPath(import.meta.url)), '..', 'package.json'), 'utf-8')
);

const program = new Command();

program
  .name('create-brix')
  .description('Brix Platform Scaffolding - governed plugin, operational and UI modules')
  .version(packageJson.version)
  // Options before the command are the program's; after it, the command's own, so phase7 --version sets the module's.
  .enablePositionalOptions();

program
  .command('phase7 <kind> <name>')
  .description('Generate a governed scaffold: plugin | operational | ui')
  .option('-o, --output-dir <dir>', 'Output directory', '.')
  .option('--display-name <name>', 'Display name')
  .option('--description <text>', 'Description')
  .option('--owner <owner>', 'Owning team or module owner', 'architecture-governance')
  .option('--vendor <vendor>', 'Vendor id', 'brix')
  .option('--license <license>', 'SPDX license id', 'Apache-2.0')
  .option('--version <version>', 'Generated module version', '0.1.0')
  .option('--runtime-version <version>', 'Exact Runtime/L2A version (default: the version this create-brix targets)')
  .option('--runtime-range <range>', 'Brix Range v1 Runtime support range (default: the next major excluded)')
  .option('--permission <id>', 'Permission id')
  .option('--endpoint-path <path>', 'HTTP endpoint path')
  .action(async (kind: string, name: string, options: {
    outputDir: string;
    displayName?: string;
    description?: string;
    owner: string;
    vendor: string;
    license: string;
    version: string;
    runtimeVersion?: string;
    runtimeRange?: string;
    permission?: string;
    endpointPath?: string;
  }) => {
    if (!KINDS.includes(kind as GovernedScaffoldKind)) {
      console.error(chalk.red(`Error: Invalid Phase 7 scaffold kind "${kind}"`));
      console.log(chalk.gray(`Supported kinds: ${KINDS.join(', ')}`));
      process.exit(1);
    }

    const config = createDefaultGovernedScaffoldConfig(
      kind as GovernedScaffoldKind,
      name,
      options.outputDir,
    );
    config.displayName = options.displayName ?? config.displayName;
    config.description = options.description ?? config.description;
    config.owner = options.owner;
    config.vendor = options.vendor;
    config.license = options.license;
    config.version = options.version;
    config.runtimeVersion = options.runtimeVersion ?? config.runtimeVersion;
    config.runtimeRange = options.runtimeRange ?? config.runtimeRange;
    config.permissionId = options.permission ?? config.permissionId;
    config.endpointPath = options.endpointPath ?? config.endpointPath;

    const spinner = ora(`Generating governed ${kind} scaffold...`).start();
    try {
      await generateGovernedScaffold(config);
      spinner.succeed(chalk.green(`Governed ${kind} scaffold created.`));
      console.log(chalk.gray(`\nLocation: ${config.outputDir}`));
    } catch (err) {
      spinner.fail(chalk.red(`Creation failed: ${err}`));
      process.exit(1);
    }
  });

program.parse();
