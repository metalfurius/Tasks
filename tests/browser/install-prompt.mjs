import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { chromium, devices } from 'playwright';

// Load the real entry, manifest, public icons, styles and install module under the
// canonical base path. Deliberately replace the authenticated app entry only in
// this test server; no production Firebase/Auth or external resources are used.
const root = process.cwd();
const prefix = '/Tasks/';
const files = new Map([
    ['', ['index.html', 'text/html; charset=utf-8']],
    ['index.html', ['index.html', 'text/html; charset=utf-8']],
    ['manifest.json', ['manifest.json', 'application/manifest+json']],
    ['styles.css', ['styles.css', 'text/css; charset=utf-8']],
    ['src/components/ui/installPrompt.css', ['src/components/ui/installPrompt.css', 'text/css; charset=utf-8']],
    ['src/components/ui/installPrompt.js', ['src/components/ui/installPrompt.js', 'text/javascript; charset=utf-8']],
    ...['android-chrome-192x192.png', 'android-chrome-512x512.png', 'apple-touch-icon.png',
        'favicon-32x32.png', 'favicon-16x16.png'].map(name => ['icons/' + name, ['icons/' + name, 'image/png']]),
    ['icons/favicon.ico', ['icons/favicon.ico', 'image/x-icon']]
]);

const server = createServer(async (request, response) => {
    try {
        const pathname = new URL(request.url, 'http://localhost').pathname;
        if (!pathname.startsWith(prefix)) {
            response.writeHead(404).end();
            return;
        }
        const relativePath = pathname.slice(prefix.length);
        response.setHeader('Cache-Control', 'no-store');
        if (relativePath === 'src/index.js') {
            response.writeHead(200, { 'Content-Type': 'text/javascript; charset=utf-8' });
            response.end('window.__taskifyRuntimeIsolated = true;');
            return;
        }
        const file = files.get(relativePath);
        if (!file) {
            response.writeHead(404).end();
            return;
        }
        const content = await readFile(join(root, file[0]));
        response.writeHead(200, { 'Content-Type': file[1] }).end(content);
    } catch {
        response.writeHead(500).end();
    }
});

let browser;
const contexts = [];
const panel = '#taskify-install';
const button = '#taskify-install-button';
const help = '#taskify-install-help-button';
const status = '#taskify-install-status';

try {
    await new Promise((resolve, reject) => {
        server.once('error', reject);
        server.listen(0, '127.0.0.1', resolve);
    });
    const origin = 'http://127.0.0.1:' + server.address().port;
    const url = origin + prefix;
    browser = await chromium.launch({ headless: true });

    async function openEntry({ mobile = true, standalone = false } = {}) {
        const context = await browser.newContext({
            ...(mobile ? devices['Pixel 7'] : { viewport: { width: 1280, height: 900 } }),
            serviceWorkers: 'block'
        });
        contexts.push(context);
        // Abort all external HTTP requests, including the existing app CDN and
        // Google sign-in artwork. This never signs into a real account.
        await context.route('**/*', route => {
            return new URL(route.request().url()).origin === origin ? route.continue() : route.abort();
        });
        await context.addInitScript(({ standalone }) => {
            // Native browser prompts are not deterministic in headless CI.
            // Suppress those in the fixture; inject synthetic offers below.
            window.addEventListener('beforeinstallprompt', event => {
                if (event.isTrusted) {
                    event.preventDefault();
                    event.stopImmediatePropagation();
                }
            });
            const realMatchMedia = window.matchMedia.bind(window);
            let standaloneMode = standalone;
            const listeners = new Set();
            const mockDisplayMode = {
                get matches() { return standaloneMode; },
                addEventListener(type, listener) { if (type === 'change') listeners.add(listener); }
            };
            window.matchMedia = query => query === '(display-mode: standalone)' ? mockDisplayMode : realMatchMedia(query);
            window.__setStandalone = matches => {
                standaloneMode = matches;
                for (const listener of listeners) listener({ matches });
            };

            window.__promptCalls = 0;
            window.__offerInstall = (mode = 'choice') => {
                const event = new Event('beforeinstallprompt', { cancelable: true });
                let resolveChoice;
                const choice = new Promise(resolve => { resolveChoice = resolve; });
                window.__resolveInstall = outcome => resolveChoice({ outcome });
                event.prompt = () => {
                    window.__promptCalls += 1;
                    if (mode === 'reject') return Promise.reject(new Error('Synthetic unavailable prompt'));
                    return mode === 'return' ? choice : Promise.resolve();
                };
                event.userChoice = choice;
                window.dispatchEvent(event);
                return event.defaultPrevented;
            };
        }, { standalone });
        const page = await context.newPage();
        await page.goto(url, { waitUntil: 'load' });
        assert.equal(await page.evaluate(() => window.__taskifyRuntimeIsolated), true);
        return page;
    }

    async function waitStatus(page, expected) {
        await page.waitForFunction(text => document.querySelector('#taskify-install-status').textContent.includes(text), expected);
    }
    async function offerAndClick(page, mode, priorCalls) {
        assert.equal(await page.evaluate(mode => window.__offerInstall(mode), mode), true);
        assert.equal(await page.evaluate(() => window.__promptCalls), priorCalls, 'No automatic prompt');
        await page.locator(button).click();
        assert.equal(await page.evaluate(() => window.__promptCalls), priorCalls + 1);
    }

    const mobile = await openEntry();
    assert.equal(await mobile.locator(panel).isVisible(), true);
    assert.equal(await mobile.locator(button).isVisible(), false);
    assert.equal(await mobile.locator(help).getAttribute('aria-expanded'), 'false');
    await mobile.locator(help).click();
    assert.equal(await mobile.locator(help).getAttribute('aria-expanded'), 'true');
    assert.match(await mobile.locator('#taskify-install-help').textContent(), /Chrome on Android/);
    assert.match(await mobile.locator('#taskify-install-help').textContent(), /Add to Home screen, if available/);
    const visibleHelp = await mobile.locator(help).boundingBox();
    const viewport = mobile.viewportSize();
    const layout = await mobile.evaluate(() => ({
        documentWidth: document.documentElement.scrollWidth,
        windowWidth: innerWidth,
        visualWidth: visualViewport?.width,
        visualScale: visualViewport?.scale,
        buttonMinHeight: getComputedStyle(document.querySelector('#taskify-install-help-button')).minHeight
    }));
    const geometry = JSON.stringify({ visibleHelp, viewport, layout });
    console.log('Mobile install control geometry: ' + geometry);
    assert.ok(visibleHelp.height >= 44 && visibleHelp.x >= 0 &&
        visibleHelp.x + visibleHelp.width <= viewport.width + 1, 'Usable mobile touch target: ' + geometry);
    assert.ok(layout.documentWidth <= viewport.width + 1, 'Mobile app must not overflow horizontally: ' + geometry);
    await mobile.locator(help).click();
    assert.equal(await mobile.locator('#taskify-install-help').isVisible(), false);

    const manifestURL = new URL(await mobile.locator('link[rel=manifest]').getAttribute('href'), url);
    const manifestResponse = await mobile.request.get(manifestURL.href);
    assert.equal(manifestResponse.ok(), true);
    assert.match(manifestResponse.headers()['content-type'], /application\/manifest\+json/);
    const manifest = await manifestResponse.json();
    const start = new URL(manifest.start_url, manifestURL);
    assert.equal(start.href, url);
    assert.equal(new URL(manifest.scope, manifestURL).href, url);
    assert.equal(new URL(manifest.id, start.origin).href, start.href, 'Explicit id preserves the old implicit /Tasks/ identity');
    assert.equal(manifest.display, 'standalone');
    for (const size of [192, 512]) {
        const icon = manifest.icons.find(icon => icon.sizes === size + 'x' + size);
        assert.ok(icon);
        const iconResponse = await mobile.request.get(new URL(icon.src, manifestURL).href);
        assert.equal(iconResponse.ok(), true);
        assert.equal(iconResponse.headers()['content-type'], 'image/png');
        const png = await iconResponse.body();
        assert.equal(png.readUInt32BE(16), size);
        assert.equal(png.readUInt32BE(20), size);
    }

    // A dismissed single-use offer can be retried only after another offer.
    await offerAndClick(mobile, 'choice', 0);
    assert.equal(await mobile.locator(button).isDisabled(), true);
    await mobile.evaluate(() => window.__resolveInstall('dismissed'));
    await waitStatus(mobile, 'Installation cancelled');
    assert.equal(await mobile.locator(button).isVisible(), false);
    assert.equal(await mobile.locator('#taskify-install-help').isVisible(), true);

    // A later offer can be accepted, but acceptance is not installation proof.
    await offerAndClick(mobile, 'return', 1);
    await mobile.evaluate(() => window.__resolveInstall('accepted'));
    await waitStatus(mobile, 'Install request accepted');
    assert.equal(await mobile.locator(panel).isVisible(), true);
    assert.equal(await mobile.locator(button).isVisible(), false);
    assert.equal(await mobile.locator(help).isVisible(), true);

    // The next browser offer can fail; manual guidance stays available.
    await offerAndClick(mobile, 'reject', 2);
    await waitStatus(mobile, 'install prompt was unavailable');
    assert.equal(await mobile.locator('#taskify-install-help').isVisible(), true);
    assert.equal(await mobile.locator(button).isVisible(), false);

    // The actual installation event (however installation was requested) hides controls.
    await mobile.evaluate(() => window.dispatchEvent(new Event('appinstalled')));
    assert.equal(await mobile.locator(panel).isVisible(), false);
    assert.equal(await mobile.evaluate(() => window.__offerInstall()), false);
    assert.equal(await mobile.evaluate(() => window.__promptCalls), 3);

    const standalone = await openEntry({ standalone: true });
    assert.equal(await standalone.locator(panel).isVisible(), false);
    assert.equal(await standalone.evaluate(() => window.__offerInstall()), false);
    await standalone.evaluate(() => window.__setStandalone(false));
    assert.equal(await standalone.locator(panel).isVisible(), true);
    assert.equal(await standalone.locator(button).isVisible(), false);
    await standalone.evaluate(() => window.__setStandalone(true));
    assert.equal(await standalone.locator(panel).isVisible(), false);

    const desktop = await openEntry({ mobile: false });
    assert.equal(await desktop.locator(panel).isVisible(), false);
    assert.equal(await desktop.evaluate(() => window.__offerInstall()), true);
    assert.equal(await desktop.locator(button).isVisible(), true);
    await desktop.evaluate(() => window.__setStandalone(true));
    assert.equal(await desktop.locator(panel).isVisible(), false);

    console.log('Install controls passed: real local entry and manifest; simulated browser offers, mobile/desktop and standalone. Native installation / Auth not tested.');
} finally {
    await Promise.all(contexts.map(context => context.close()));
    await browser?.close();
    if (server.listening) await new Promise(resolve => server.close(resolve));
}
