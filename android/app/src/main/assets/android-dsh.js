// The real engine lives in DSH Go's Linux runtime, not the gateway's PATH.
(() => {
  if (window.androidDshFetch) return;
  const original = window.fetch.bind(window);
  window.androidDshFetch = original;
  let pending = Promise.resolve();
  const runtime = original('/api/android/dsh-go/status').then(r => r.json());
  const normalize = data => {
    if (Array.isArray(data?.agents)) {
      const agent = data.agents.find(a => a.id === 'dsh');
      if (agent) agent.cliMissing = false;
    }
    return data;
  };
  runtime.then(info => {
    if (!info.ready) return;
    const tag = cliTag;
    cliTag = function (agent) {
      if (agent.id !== 'dsh') return tag(agent);
      const label = document.createElement('span');
      label.className = 'ag-cli';
      label.textContent = 'DSH Go ' + info.version;
      label.title = info.error || 'DeepSeek Harness in the DSH Go runtime';
      return label;
    };
    if (typeof state !== 'undefined' && state?.agents) {
      normalize(state);
      renderAgents();
    }
  }).catch(() => {});
  const decorate = async (result, url) => {
    const response = await result;
    if (url.origin !== location.origin || !/^\/api\/(?:state|set|agents\/)/.test(url.pathname)) return response;
    const info = await runtime.catch(() => null);
    if (!info?.ready || !response.ok || !response.headers.get('content-type')?.includes('application/json')) return response;
    let data;
    try { data = await response.clone().json(); } catch { return response; }
    if (!Array.isArray(data?.agents)) return response;
    const headers = new Headers(response.headers);
    headers.delete('content-length');
    return new Response(JSON.stringify(normalize(data)), {status: response.status, statusText: response.statusText, headers});
  };
  const synchronize = async phase => {
    const response = await original('/api/android/dsh-go/sync?phase=' + phase, {method: 'POST'});
    if (!response.ok) {
      const result = await response.json();
      throw new Error(result.error || 'DSH Go configuration synchronization failed');
    }
  };
  window.fetch = function (input, options) {
    const url = new URL(input instanceof Request ? input.url : input, location.href);
    const method = options?.method || (input instanceof Request ? input.method : 'GET');
    let dsh = /^\/api\/(?:agents\/(?:connect|disconnect|disconnect-offline|reapply|keep|stage)\/dsh|agent-models\/dsh)$/.test(url.pathname);
    if (url.pathname === '/api/set' && typeof options?.body === 'string') {
      try { dsh = JSON.parse(options.body).agent === 'dsh'; } catch { /* The core reports malformed bodies. */ }
    }
    if (url.origin !== location.origin || method !== 'POST' || !dsh) return decorate(original(input, options), url);
    const run = async () => {
      await synchronize('before');
      try {
        const response = await original(input, options);
        await synchronize(response.ok ? 'after' : 'cancel');
        return decorate(Promise.resolve(response), url);
      } catch (error) {
        await synchronize('cancel').catch(() => {});
        throw error;
      }
    };
    const result = pending.then(run, run);
    pending = result.catch(() => {});
    return result;
  };
})();
