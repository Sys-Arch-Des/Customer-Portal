// Run from the repo root with Node 22. Print evidence without machine names or IPs.
import { execFileSync } from 'node:child_process';
import { statfsSync } from 'node:fs';
import { totalmem } from 'node:os';
import { pathToFileURL } from 'node:url';

const GiB = 1024 ** 3;
const roles = { 1: 'tag:cp-backend', 2: 'tag:cp-backend', 3: 'tag:cp-frontend' };

export function check(machine, { ram, disk, workspace, status }) {
  const tag = roles[machine];
  if (!tag) throw new Error('Expected machine 1, 2 or 3');
  return [
    [ram >= 2 * GiB, 'Docker RAM', ram],
    [disk >= 10 * GiB, 'Docker free disk', disk],
    [workspace >= 10 * GiB, 'Workspace free disk', workspace],
    [status?.BackendState === 'Running' && status.Self?.Online === true, 'Tailscale connected'],
    [status?.Self?.Tags?.includes(tag) === true, tag],
  ];
}

function run(command, ...args) {
  try {
    return execFileSync(command, args, {
      encoding: 'utf8', timeout: 90000, stdio: ['ignore', 'pipe', 'pipe'],
    }).trim();
  } catch {
    console.error(command + ' failed. Check installation, engine and connectivity.');
    return '';
  }
}

function main(machine) {
  if (!Object.hasOwn(roles, machine)) {
    console.error('Usage: node deploy/check-laptop.mjs <1|2|3>');
    return 2;
  }
  const fs = statfsSync('.');
  const ram = Number(run('docker', 'info', '--format', '{{.MemTotal}}'));
  const df = run('docker', 'run', '--rm', '--network', 'none', 'alpine:3.22', 'df', '-Pk', '/');
  const disk = Number(df.split('\n').at(-1).split(/\s+/)[3]) * 1024;
  const status = JSON.parse(run('tailscale', 'status', '--json') || 'null');
  const checks = check(machine, { ram, disk, workspace: fs.bavail * fs.bsize, status });
  console.log('Machine', machine, new Date().toISOString(), 'Host RAM', (totalmem() / GiB).toFixed(2), 'GiB');
  for (const [passed, label, bytes] of checks) {
    console.log(passed ? 'PASS' : 'FAIL', label,
      Number.isFinite(bytes) ? (bytes / GiB).toFixed(2) + ' GiB' : '');
  }
  return checks.every(([passed]) => passed) ? 0 : 1;
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.exitCode = main(process.argv[2]);
}
