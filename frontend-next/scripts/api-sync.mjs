#!/usr/bin/env node
// Keeps the checked-in OpenAPI snapshot (openapi/platform.json) and the generated client types
// (src/types/generated/platform-api.d.ts) in step with the backend.
//
//   bun run api:sync          export the spec from the backend, write the snapshot, run codegen
//   bun run api:check         same export into a temp dir; exit 1 if either checked-in file differs
//   bun run api:check:types   offline: only check the generated types match the checked-in snapshot
//
// The export runs the backend's OpenApiSnapshotExportIT (Spring Boot + Testcontainers Postgres,
// MockMvc GET /v3/api-docs). It needs a JDK and a Docker daemon for Testcontainers, but no
// `docker compose` stack and no running backend.
import { execFileSync } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const frontend = join(dirname(fileURLToPath(import.meta.url)), '..');
const backend = join(frontend, '..', 'backend');
const SNAPSHOT = join(frontend, 'openapi', 'platform.json');
const TYPES = join(frontend, 'src', 'types', 'generated', 'platform-api.d.ts');
// MockMvc reports http://localhost; the snapshot keeps the host-published backend port so the
// file does not churn depending on how it was produced.
const SERVERS = [{ url: 'http://localhost:28080', description: 'Generated server url' }];

const mode = process.argv[2] ?? 'sync';
if (!['sync', 'check', 'check-types'].includes(mode)) {
  console.error(`usage: api-sync.mjs [sync|check|check-types]`);
  process.exit(2);
}

const work = mkdtempSync(join(tmpdir(), 'api-sync-'));
let exitCode = 0;
try {
  if (mode === 'check-types') {
    const types = join(work, 'platform-api.d.ts');
    codegen(SNAPSHOT, types);
    exitCode = report([[TYPES, types]]) ? 0 : 1;
  } else {
    exitCode = syncOrCheck();
  }
} finally {
  rmSync(work, { recursive: true, force: true });
}
process.exit(exitCode);

function syncOrCheck() {
  const snapshot = join(work, 'platform.json');
  const types = join(work, 'platform-api.d.ts');
  exportSpec(snapshot);
  codegen(snapshot, types);

  if (mode === 'check') return report([[SNAPSHOT, snapshot], [TYPES, types]]) ? 0 : 1;

  writeFileSync(SNAPSHOT, readFileSync(snapshot));
  writeFileSync(TYPES, readFileSync(types));
  console.log('api:sync: wrote openapi/platform.json and src/types/generated/platform-api.d.ts');
  return 0;
}

function exportSpec(out) {
  const raw = join(dirname(out), 'raw-api-docs.json');
  const gradlew = join(backend, process.platform === 'win32' ? 'gradlew.bat' : 'gradlew');
  console.log('api-sync: exporting /v3/api-docs via OpenApiSnapshotExportIT (Testcontainers)...');
  execFileSync(
    gradlew,
    [':platform-bootstrap:test', '--tests', '*OpenApiSnapshotExportIT', '--rerun', '-q'],
    { cwd: backend, stdio: 'inherit', env: { ...process.env, OPENAPI_SNAPSHOT_OUT: raw } }
  );
  if (!existsSync(raw)) {
    throw new Error('OpenApiSnapshotExportIT produced no file (was the test skipped?)');
  }
  const spec = JSON.parse(readFileSync(raw, 'utf8'));
  spec.servers = SERVERS;
  // Same layout as the checked-in file: 4-space indent, no trailing newline.
  writeFileSync(out, JSON.stringify(spec, null, 4));
}

function codegen(input, output) {
  execFileSync(
    join(frontend, 'node_modules', '.bin', 'openapi-typescript'),
    [input, '-o', output],
    { cwd: frontend, stdio: ['ignore', 'ignore', 'inherit'] }
  );
}

function report(pairs) {
  let clean = true;
  for (const [committed, fresh] of pairs) {
    const name = committed.slice(frontend.length + 1);
    if (existsSync(committed) && readFileSync(committed).equals(readFileSync(fresh))) {
      console.log(`ok     ${name}`);
      continue;
    }
    clean = false;
    console.error(`DRIFT  ${name}`);
    try {
      execFileSync('git', ['diff', '--no-index', '--stat', committed, fresh], { stdio: 'inherit' });
    } catch {
      // git diff exits 1 when the files differ; the stat is already printed.
    }
  }
  if (!clean) console.error('Out of date: run `bun run api:sync` and commit the result.');
  return clean;
}
