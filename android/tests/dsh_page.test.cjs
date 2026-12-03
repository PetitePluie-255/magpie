const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const source = fs.readFileSync(path.join(__dirname, '../app/src/main/assets/android-dsh.js'), 'utf8');

async function fixture(failingSync = 0) {
  const calls = [];
  let syncs = 0;
  const context = {
    URL, Request, Response, Headers,
    location: {href: 'http://127.0.0.1:3430/', origin: 'http://127.0.0.1:3430'},
    document: {createElement: () => ({})},
    state: {agents: [{id: 'dsh', cliMissing: true}]},
    cliTag: () => 'other-agent',
    renderAgents: () => {},
    fetch: async (input) => {
      const url = new URL(input instanceof Request ? input.url : input, 'http://127.0.0.1:3430/');
      calls.push(url.pathname + url.search);
      if (url.pathname.endsWith('/status')) return Response.json({ready: true, version: '0.2.2-rc.1'});
      if (url.pathname.endsWith('/sync')) {
        syncs++;
        return Response.json(syncs === failingSync ? {error: 'source conflict'} : {}, {status: syncs === failingSync ? 409 : 200});
      }
      return Response.json({agents: [{id: 'dsh', cliMissing: true}]});
    },
  };
  context.window = context;
  vm.runInNewContext(source, context);
  await new Promise(resolve => setImmediate(resolve));
  calls.length = 0;
  return {context, calls};
}

const pick = context => context.fetch('/api/set', {method: 'POST', body: JSON.stringify({agent: 'dsh', field: 'model', value: 'fixture-model'})});

test('verified mobile runtime is rendered and incoming state stays normalized', async () => {
  const {context} = await fixture();
  assert.equal(context.state.agents[0].cliMissing, false);
  assert.equal(context.cliTag({id: 'dsh'}).textContent, 'DSH Go 0.2.2-rc.1');
  assert.equal(context.cliTag({id: 'codex'}), 'other-agent');
  const state = await (await context.fetch('/api/state')).json();
  assert.equal(state.agents[0].cliMissing, false);
});

test('successful picks wait for source writeback and serialize repeated picks', async () => {
  const {context, calls} = await fixture();
  await Promise.all([pick(context), pick(context)]);
  assert.deepEqual(calls, ['/api/android/dsh-go/sync?phase=before', '/api/set', '/api/android/dsh-go/sync?phase=after', '/api/android/dsh-go/sync?phase=before', '/api/set', '/api/android/dsh-go/sync?phase=after']);
});

test('source conflicts before or after a pick are reported as errors', async () => {
  for (const failingSync of [1, 2]) {
    const {context, calls} = await fixture(failingSync);
    await assert.rejects(pick(context), /source conflict/);
    assert.equal(calls.includes('/api/set'), failingSync === 2);
  }
});

test('other agents and external origins retain ordinary fetch behavior', async () => {
  const {context, calls} = await fixture();
  await context.fetch('/api/set', {method: 'POST', body: JSON.stringify({agent: 'codex'})});
  await context.fetch('https://fixture.example/api/set', {method: 'POST', body: JSON.stringify({agent: 'dsh'})});
  assert.deepEqual(calls, ['/api/set', '/api/set']);
});
