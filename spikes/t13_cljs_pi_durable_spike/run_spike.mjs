#!/usr/bin/env node
import { mkdtempSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';
import { run_worker, read_audit_replay } from './dist/kipina_pi_durable.mjs';

const args = process.argv.slice(2);
if (args[0] === '--child') {
  const storePath = args[1];
  const crashAfter = args[2] === 'none' ? null : args[2];
  await run_worker(storePath, crashAfter);
  process.exit(0);
}

console.log('=== Spike T13: Squint CLJS + @earendil-works/pi-durable (node:sqlite) ===');
const dir = mkdtempSync(join(tmpdir(), 'kipina-t13-'));
const storePath = join(dir, 'kipina.pi-durable.sqlite');

try {
  // 1. Child #1 runs phases 'plan' and 'execute', then dies via SIGKILL
  const t1 = performance.now();
  const c1 = spawnSync(process.execPath, [import.meta.filename, '--child', storePath, 'execute'], {
    encoding: 'utf8',
  });
  process.stdout.write(c1.stdout || '');
  if (c1.signal !== 'SIGKILL') {
    console.error(c1.stderr || '');
    throw new Error(`Expected child #1 to die with SIGKILL, got status=${c1.status} signal=${c1.signal}`);
  }
  console.log(`1. Atomic Phase Commit + SIGKILL PASS: child #1 killed (${(performance.now() - t1).toFixed(1)} ms)`);

  // 2. Child #2 opens the same SQLite store and resumes automatically from 'artifact'
  const t2 = performance.now();
  const c2 = spawnSync(process.execPath, [import.meta.filename, '--child', storePath, 'none'], {
    encoding: 'utf8',
  });
  process.stdout.write(c2.stdout || '');
  if (c2.status !== 0) {
    console.error(c2.stderr || '');
    throw new Error(`Child #2 failed with status=${c2.status}`);
  }
  const resumeMs = (performance.now() - t2).toFixed(1);
  if (!(c2.stdout || '').includes('committed phase=artifact')) {
    throw new Error('Expected child #2 to resume directly at phase=artifact');
  }
  console.log(`2. Automatic Crash-Safe Resume PASS: resumed at phase=artifact in ${resumeMs} ms`);

  // 3. Read-only deterministic audit replay
  const rows = await read_audit_replay(storePath);
  const stages = rows.map((r) => r.stage);
  if (JSON.stringify(stages) !== JSON.stringify(['plan', 'execute', 'artifact'])) {
    throw new Error(`Expected exact 3 unique stages, got ${JSON.stringify(stages)}`);
  }
  const diskKb = (statSync(storePath).size / 1024).toFixed(1);
  console.log(`3. Read-Only Audit Replay PASS: ${rows.length} atomic entries [${stages.join(' -> ')}] | Disk: ${diskKb} KB`);
  console.log('=== SPIKE T13: ALL CHECKS PASSED ===');
} finally {
  rmSync(dir, { recursive: true, force: true });
}
