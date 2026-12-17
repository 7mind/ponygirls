import { test } from 'node:test';
import { serveShell, SHELL_BASE, UNTIL } from './shared-ui.mjs';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile, mkdtemp, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';

// Behavioral / Active / Blackbox / Good Communication; specified source-view
// behavior, with a controlled clipboard boundary for success/denial coverage.
for (const scenario of ['markdown', 'render-failure', 'image', 'no-shell']) {
  test(`raw Markdown controls: ${scenario}`, async () => {
    assert.ok(process.env.CHROMIUM_BIN, 'set CHROMIUM_BIN');
    const text = scenario === 'render-failure' ? '```mermaid\na-->b\n```\n'.repeat(33) : '# Héllo\r\n\r\n> quote\r\n- item\r\n\tindent\r\n```html\r\n<script>window.uploadExecuted=true</script>\r\n```\r\n<img src="https://example.invalid/unwanted">\r\n';
    const noShell = scenario === 'no-shell';
    const template = await readFile(new URL('../dist/index.html', import.meta.url), 'utf8');
    const page = noShell ? template.replace(/<!--manure-shell-->[\s\S]*?<!--\/manure-shell-->/, '') : template;
    const html = page.replaceAll('__MANURE_ASSET_BASE__', '/assets').replaceAll('__MANURE_SHELL_BASE__', SHELL_BASE).replaceAll('__MANURE_PATH__', 'readme.md').replaceAll('__MANURE_RAW_URL__', '/__manure/raw/readme.md').replaceAll('__MANURE_DOWNLOAD_URL__', '/download').replaceAll('__MANURE_CREATED_AT__', '2026-01-02T03:04:05Z').replaceAll('__MANURE_KIND__', scenario === 'image' ? 'image' : 'markdown').replace('</body>', '<script type="module" src="/probe.js"></script></body>');
    const probe = `const check = (value, message) => { if (!value) throw new Error(message); };
      ${UNTIL}
      (async () => {
        try {
          await until(() => !document.querySelector('#status').textContent, 'preview did not finish loading');
          const copy = document.querySelector('#copy-raw');
          const formatted = document.querySelector('#copy-formatted');
          const modes = document.querySelector('[role=group][aria-label="Markdown view"]');
          if (${JSON.stringify(scenario)} === 'image') {
            check(copy.hidden && formatted.hidden, 'copy controls must be hidden for images');
            check(modes.hidden, 'no Markdown view switch for images');
          } else if (${noShell}) {
            check(copy.innerText === 'Copy raw', 'without hydrated icons, Copy raw keeps visible text');
            check(document.querySelector('#download').innerText === 'Download original', 'without hydrated icons, Download original keeps visible text');
            const preview = document.querySelector('#markdown-preview');
            const geometry = () => preview.getBoundingClientRect();
            check(geometry().width === 768 && geometry().x === (innerWidth - 768) / 2, 'Fixed reading column is centered without the content shell: ' + geometry().width);
            document.querySelector('button[aria-label="Document width"]').click();
            document.querySelector('[role=menuitemradio][data-width="50"]').click();
            check(geometry().width === document.body.clientWidth / 2 && geometry().x === (innerWidth - geometry().width) / 2, '50% is centered without the content shell');
          } else {
            const [rendered, raw] = [...modes.querySelectorAll('button')];
            check(!modes.hidden && rendered.textContent === 'Rendered' && raw.textContent === 'Raw', 'Rendered | Raw switch');
            const panels = [document.getElementById('markdown-preview'), document.getElementById('markdown-source')];
            check(!panels[0].hidden && panels[1].hidden && rendered.getAttribute('aria-pressed') === 'true', 'rendered initially selected');
            raw.click();
            check(panels[0].hidden && !panels[1].hidden && raw.getAttribute('aria-pressed') === 'true', 'raw selected');
            check(panels[1].textContent === ${JSON.stringify(text)}, 'raw text must be exact, including CRLF');
            check(!panels[1].querySelector('img,script'), 'source must be inert');
            check(panels[1].querySelector('.source-code'), 'fences highlighted');
            rendered.click();
            check(!panels[0].hidden && panels[1].hidden, 'switch returns to the rendered view');
            const toast = () => document.querySelector('#toasts').textContent;
            const press = () => { document.querySelector('#toasts').replaceChildren(); copy.click(); };
            let copied;
            Object.defineProperty(navigator, 'clipboard', {configurable:true,value:{writeText:async text => {copied=text;}}});
            press();
            await until(() => toast() === 'Raw Markdown copied.', 'success feedback');
            check(copied === ${JSON.stringify(text)}, 'copy must preserve raw text');
            if (${JSON.stringify(scenario)} === 'render-failure') check(formatted.hidden && formatted.disabled, 'no formatted copy without a preview');
            else {
              check(!formatted.hidden && !formatted.disabled, 'formatted copy offered');
              raw.click();
              let rich;
              class ClipboardItemProbe { constructor(values) { this.values = values; } }
              Object.defineProperty(window, 'ClipboardItem', {configurable:true,value:ClipboardItemProbe});
              navigator.clipboard.write = async items => {
                const item = items[0];
                rich = {count:items.length, types:Object.keys(item.values).sort(),
                  html:await item.values['text/html'].text(), plain:await item.values['text/plain'].text()};
              };
              document.querySelector('#toasts').replaceChildren(); formatted.click();
              await until(() => rich && toast(), 'formatted copy feedback');
              check(rich.count === 1 && rich.types.join(',') === 'text/html,text/plain', 'rich and plain clipboard representations');
              check(panels[0].hidden && !panels[1].hidden, 'formatted copy does not change the selected view');
              const fragment = document.createElement('template'); fragment.innerHTML = rich.html;
              check(fragment.content.querySelector('h1').textContent.trim() === 'Héllo', 'rendered heading copied');
              check(fragment.content.querySelector('blockquote') && fragment.content.querySelector('li'), 'rendered quote and list copied');
              check(!fragment.content.querySelector('script,button,[data-manure-viewer-ui]'), 'viewer controls and active content excluded');
              check(rich.plain.includes('Héllo') && rich.plain.includes('quote') && rich.plain.includes('item'), 'plain-text fallback copied');
              check(!rich.plain.includes('Copy'), 'plain-text fallback excludes viewer controls');
              navigator.clipboard.write = async () => {throw new Error('denied');};
              document.querySelector('#toasts').replaceChildren(); formatted.click();
              await until(() => toast() && !formatted.disabled, 'formatted copy denial feedback and retry');
            }
            navigator.clipboard.writeText = async () => {throw new Error('denied');};
            press();
            await until(() => toast().includes('Could not copy'), 'denial feedback');
            await until(() => !copy.disabled, 'copy can retry');
            Object.defineProperty(navigator, 'clipboard', {value:undefined});
            press();
            await until(() => toast().includes('in Raw'), 'manual copy guidance');
            raw.click();
            check(!panels[1].hidden && panels[1].textContent === ${JSON.stringify(text)}, 'raw survives copy failure');
            check(!window.uploadExecuted, 'uploaded scripts never execute');
            if (${JSON.stringify(scenario)} === 'render-failure') check(panels[0].querySelector('[role=alert]'), 'preview error remains visible in the rendered view');
          }
          check(document.querySelector('#download').getAttribute('href').endsWith('/download'), 'download retained');
          document.body.dataset.result = 'passed';
        } catch(error) { document.body.dataset.result = error.message; }
      })();`;
    let fetches = 0;
    const server = createServer(async (req, res) => {
      try {
        if (req.url === '/') { res.setHeader('content-type', 'text/html'); res.end(html); }
        else if (req.url === '/probe.js') { res.setHeader('content-type', 'text/javascript'); res.end(probe); }
        else if (req.url === '/__manure/raw/readme.md') { fetches++; res.end(text); }
        else if (await serveShell(req, res)) { /* shared design system */ }
      else if (/^\/assets\/[\w.-]+$/.test(req.url)) {
          res.setHeader('content-type', req.url.endsWith('.css') ? 'text/css' : 'text/javascript');
          res.end(await readFile(new URL(`../dist/${req.url.split('/').pop()}`, import.meta.url)));
        } else { res.statusCode = 404; res.end(); }
      } catch { res.statusCode = 500; res.end(); }
    });
    await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
    const profile = await mkdtemp(join(tmpdir(), 'manure-raw-'));
    try {
      const { stdout } = await promisify(execFile)(process.env.CHROMIUM_BIN, [
        '--headless', '--no-sandbox', '--disable-gpu', '--disable-dev-shm-usage', `--user-data-dir=${profile}`,
        ...(noShell ? ['--window-size=1200,800'] : []), '--dump-dom', '--virtual-time-budget=10000', `http://127.0.0.1:${server.address().port}/`,
      ], { timeout:30000, maxBuffer:4 * 1024 * 1024 });
      assert.match(stdout, /data-result="passed"/, stdout.match(/data-result="[^"]*"/)?.[0] || 'probe did not finish');
      assert.equal(fetches, 1, 'tabs and copy must reuse fetched text');
    } finally { await new Promise(resolve => server.close(resolve)); await rm(profile, {recursive:true, force:true}); }
  });
}
