import assert from 'node:assert/strict';
import test from 'node:test';
import { check } from './check-laptop.mjs';

const GiB = 1024 ** 3;
const online = (tag) => ({ BackendState: 'Running', Self: { Online: true, Tags: [tag] } });
const laptop = { ram: 2 * GiB, disk: 10 * GiB, workspace: 10 * GiB, status: online('tag:cp-backend') };

function failures(machine, overrides = {}) {
  return check(machine, { ...laptop, ...overrides }).filter(([ok]) => !ok).map(([, label]) => label);
}

test('Machines 1 and 2 require the backend tag and Machine 3 requires frontend', () => {
  assert.deepEqual(failures(1), []);
  assert.deepEqual(failures(2), []);
  assert.deepEqual(failures(3), ['tag:cp-frontend']);
  assert.deepEqual(failures(3, { status: online('tag:cp-frontend') }), []);
  assert.throws(() => check(4, laptop));
});

test('a large Docker VM disk cannot hide an exhausted host drive', () => {
  assert.deepEqual(failures(1, { workspace: GiB }), ['Workspace free disk']);
  assert.deepEqual(failures(1, { disk: NaN, ram: GiB }), ['Docker RAM', 'Docker free disk']);
});

test('an offline or missing Tailscale client cannot pass', () => {
  assert.deepEqual(failures(2, { status: null }), ['Tailscale connected', 'tag:cp-backend']);
  const status = online('tag:cp-backend');
  status.Self.Online = false;
  assert.deepEqual(failures(2, { status }), ['Tailscale connected']);
});
