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
 * @file brix-range.ts
 * @description Versions and version ranges as a manifest writes them: Brix Range v1 (root BRX-RS-CAP-007 to CAP-010)
 * @module @brix-sdk/create-brix
 *
 * The runtime reads the generated manifests by the same rule (io.runtime.manifest.version.BrixRange), so what the
 * scaffold writes is what a host takes. Both are tested with platform-devtools/schemas/brix-range.v1.vectors.json.
 */

/** An exact version. Its build metadata says nothing about precedence, so it is not kept. */
export interface Version {
  readonly release: readonly number[];
  readonly preRelease: readonly string[];
}

interface Bound {
  readonly version: Version;
  readonly inclusive: boolean;
}

/** The versions between two bounds. */
export interface BrixRange {
  readonly lower: Bound;
  readonly upper: Bound;
}

const NUMBER = '(0|[1-9][0-9]{0,8})';
const IDENTIFIER = '(?:0|[1-9][0-9]*|[0-9]*[A-Za-z-][0-9A-Za-z-]*)';
const BUILD = '[0-9A-Za-z-]+';
const VERSION_PATTERN = new RegExp(`^${NUMBER}\\.${NUMBER}\\.${NUMBER}`
  + `(?:-(${IDENTIFIER}(?:\\.${IDENTIFIER})*))?(?:\\+${BUILD}(?:\\.${BUILD})*)?$`);
const BOUNDS_PATTERN = /^(>=?)([^ ]+) (<=?)([^ ]+)$/;

/** Matches a version's text. One of more than 256 characters is no version, as in the runtime. */
function matchVersion(text: string): RegExpExecArray | null {
  return text.length <= 256 ? VERSION_PATTERN.exec(text) : null;
}

/**
 * Reads an exact version, such as 1.4.0 or 1.4.0-rc.1.
 *
 * @throws Error when the text is no version
 */
export function parseVersion(text: string): Version {
  const match = matchVersion(text);
  if (!match) {
    throw new Error(`'${text}' is no version: expected <major>.<minor>.<patch>, such as 1.4.0 or 1.4.0-rc.1`);
  }
  return {
    release: [Number(match[1]), Number(match[2]), Number(match[3])],
    preRelease: match[4]?.split('.') ?? [],
  };
}

/**
 * Reads a range: an exact version, or a lower and an upper bound with one space between them.
 *
 * @throws Error when the text is no range, or no version can fit it
 */
export function parseRange(text: string): BrixRange {
  if (matchVersion(text)) {
    const exact = { version: parseVersion(text), inclusive: true };
    return { lower: exact, upper: exact };
  }
  const match = BOUNDS_PATTERN.exec(text);
  if (!match || !matchVersion(match[2]) || !matchVersion(match[4])) {
    throw new Error(`'${text}' is no Brix Range v1: expected an exact version, such as 1.4.0, or a lower and an upper `
      + 'bound with one space between them, such as >=1.2.0 <2.0.0');
  }
  const lower = { version: parseVersion(match[2]), inclusive: match[1] === '>=' };
  const upper = { version: parseVersion(match[4]), inclusive: match[3] === '<=' };
  if (compare(lower.version, upper.version) >= 0) {
    throw new Error(`No version fits '${text}': its lower bound is not below its upper bound`);
  }
  return { lower, upper };
}

/**
 * Whether a version fits a range. A prerelease fits only a range that names a prerelease of the same release.
 */
export function contains(range: BrixRange, version: Version): boolean {
  const aboveLower = compare(version, range.lower.version);
  const belowUpper = compare(range.upper.version, version);
  return (aboveLower > 0 || (aboveLower === 0 && range.lower.inclusive))
    && (belowUpper > 0 || (belowUpper === 0 && range.upper.inclusive))
    && (version.preRelease.length === 0
      || isPreReleaseOf(range.lower.version, version) || isPreReleaseOf(range.upper.version, version));
}

function isPreReleaseOf(version: Version, other: Version): boolean {
  return version.preRelease.length > 0 && version.release.every((number, index) => number === other.release[index]);
}

/** Orders versions by the precedence of Semantic Versioning 2.0.0, section 11. */
function compare(left: Version, right: Version): number {
  for (let index = 0; index < left.release.length; index++) {
    if (left.release[index] !== right.release[index]) {
      return left.release[index] - right.release[index];
    }
  }
  if (left.preRelease.length === 0 || right.preRelease.length === 0) {
    // The release comes after all its prereleases.
    return right.preRelease.length - left.preRelease.length;
  }
  for (let index = 0; index < Math.min(left.preRelease.length, right.preRelease.length); index++) {
    const result = compareIdentifiers(left.preRelease[index], right.preRelease[index]);
    if (result !== 0) {
      return result;
    }
  }
  return left.preRelease.length - right.preRelease.length;
}

function compareIdentifiers(left: string, right: string): number {
  const number = /^[0-9]+$/.test(left);
  if (number !== /^[0-9]+$/.test(right)) {
    return number ? -1 : 1;
  }
  if (number && left.length !== right.length) {
    // A number has no leading zero, so the longer of two is the greater.
    return left.length - right.length;
  }
  return left === right ? 0 : left < right ? -1 : 1;
}
