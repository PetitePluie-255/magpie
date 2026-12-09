// Inspect the installed lab APK's real WebView. Never attach to a phone or
// the ordinary app. Usage: node android/tests/layout_device.cjs emulator-5554
const assert = require('node:assert/strict');
const {execFileSync} = require('node:child_process');
const serial = process.argv[2];
assert.match(serial || '', /^emulator-\d+$/);
const adb = process.env.ADB || 'adb';
const run = (...args) => execFileSync(adb, ['-s', serial, ...args], {encoding: 'utf8'}).trim();
const pid = run('shell', 'pidof', 'ai.magpie.android.lab');
assert.match(pid, /^\d+$/);
const port = run('forward', 'tcp:0', `localabstract:webview_devtools_remote_${pid}`);

async function main() {
  const targets = await (await fetch(`http://127.0.0.1:${port}/json/list`)).json();
  assert.equal(targets.length, 1, 'Launch a single lab Activity before testing');
  const socket = new WebSocket(targets[0].webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
  let sequence = 0;
  const call = (method, params = {}) => new Promise((resolve, reject) => {
    const id = ++sequence;
    const timer = setTimeout(() => {
      socket.removeEventListener('message', listener);
      reject(new Error(`Timed out: ${method}`));
    }, 15000);
    const listener = event => {
      const message = JSON.parse(event.data);
      if (message.id !== id) return;
      clearTimeout(timer);
      socket.removeEventListener('message', listener);
      message.error ? reject(new Error(message.error.message)) : resolve(message.result);
    };
    socket.addEventListener('message', listener);
    socket.send(JSON.stringify({id, method, params}));
  });
  const evaluate = async expression => {
    const result = await call('Runtime.evaluate', {expression, returnByValue: true, awaitPromise: true});
    assert.ok(!result.exceptionDetails, JSON.stringify(result.exceptionDetails));
    return result.result.value;
  };
  const settle = () => evaluate('new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve(true))))');
  const metrics = () => evaluate(`(() => {
    const view = document.querySelector('#view-agents');
    const rows = [...document.querySelectorAll('.ag-install-row')];
    const commands = [...document.querySelectorAll('.ag-install-cmd')];
    return {
      viewOverflow: view.scrollWidth - view.clientWidth,
      rowOverflow: Math.max(0, ...rows.map(row => row.scrollWidth - row.clientWidth)),
      commandOverflow: Math.max(0, ...commands.map(row => row.scrollWidth - row.clientWidth)),
      commands: commands.length,
      top: document.querySelector('.top').getBoundingClientRect().top,
      copies: commands.every(row => row.querySelector('.copy').getBoundingClientRect().width >= 44),
      wraps: commands.every(row => getComputedStyle(row.querySelector('code')).whiteSpace === 'pre-wrap')
    };
  })()`);
  const originalLocale = await evaluate('locale');
  try {
    await call('Emulation.setTouchEmulationEnabled', {enabled: true, maxTouchPoints: 5});
    await evaluate("show('agents')");
    for (const [width, height] of [[320, 740], [360, 800], [412, 842], [760, 1000], [915, 412]]) {
      await call('Emulation.setDeviceMetricsOverride', {width, height, deviceScaleFactor: 1, mobile: true});
      for (const language of ['en', 'zh', 'zh-TW', 'ja', 'de']) {
        await evaluate(`setLocale(${JSON.stringify(language)}); renderAgents()`);
        await settle();
        const result = await metrics();
        assert.ok(result.commands > 0, 'No real install commands rendered');
        assert.ok(result.viewOverflow <= 1 && result.rowOverflow <= 1 && result.commandOverflow <= 1, JSON.stringify({width, height, language, ...result}));
        assert.ok(result.copies && result.wraps, 'Commands must wrap and copy targets stay tappable');
        assert.equal(result.top, 0, 'Header gained a web-level top spacer');
      }
      console.log(`PASS: ${width}×${height}, five languages, card bounds and copy targets`);
    }
    await call('Emulation.setDeviceMetricsOverride', {width: 412, height: 842, deviceScaleFactor: 1, mobile: true});
    await evaluate("document.getElementById('android-layout-style').disabled = true");
    await settle();
    assert.ok((await metrics()).viewOverflow > 1, 'Fixture must reproduce the original overflow without the fix');
    await evaluate("document.getElementById('android-layout-style').disabled = false");
    console.log('PASS: removing the layout adapter reproduces the original overflow');
    for (const page of ['sessions', 'library', 'providers', 'settings']) {
      await evaluate(`show(${JSON.stringify(page)})`);
      await settle();
      const overflow = await evaluate(`(() => { const page = document.querySelector('#view-${page}'); return page.scrollWidth - page.clientWidth; })()`);
      assert.ok(overflow <= 1, `${page} overflows by ${overflow}px`);
      console.log(`PASS: ${page} has no page-level horizontal overflow`);
    }
  } finally {
    await evaluate(`document.getElementById('android-layout-style').disabled = false; setLocale(${JSON.stringify(originalLocale)}); show('agents')`);
    await call('Emulation.clearDeviceMetricsOverride');
    await call('Emulation.setTouchEmulationEnabled', {enabled: false});
    socket.close();
  }
}
main().catch(error => { console.error(error); process.exitCode = 1; }).finally(() => run('forward', '--remove', `tcp:${port}`));
