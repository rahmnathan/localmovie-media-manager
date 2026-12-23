// Opens the built web UI in a real browser against a fake API and checks that the main views render.
// Catches what a successful webpack build does not: 7.196 compiled fine but threw on load, leaving a blank page.
//
// Run it through scripts/ui-smoke-test.sh, which supplies the browser. With a local Chrome instead:
//   CHROME_CHANNEL=chrome node scripts/ui-smoke-test.mjs [static-dir] [index.html] [output-dir]
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { mkdir, readFile } from 'node:fs/promises';
import path from 'node:path';
import { chromium } from 'playwright-core';

const staticDir = path.resolve(process.argv[2] ?? 'target/classes/static');
const indexHtml = path.resolve(process.argv[3] ?? 'target/classes/templates/index.html');
const outputDir = path.resolve(process.argv[4] ?? 'target/ui-smoke-test');
const TIMEOUT_MS = 10_000;

// --- Fake API, shaped like MediaFileDto / SignedUrls ---

const item = (mediaFileId, mediaFileType, mediaType, title, extra = {}) => ({
    mediaFileId,
    mediaFileType,
    fileName: `${title}.mp4`,
    path: `Movies/${title}.mp4`,
    streamable: true,
    favorite: false,
    mediaViews: [],
    parent: null,
    ...extra,
    media: {
        mediaType, title, imdbRating: '8.1', metaRating: '77', releaseYear: '1999', runtimeMinutes: 102,
        genre: 'Action, Comedy', actors: 'Smoke Actor', plot: `Plot of ${title}`, number: null, ...extra.media
    }
});

const movie = item('movie-1', 'MOVIE', 'MOVIE', 'Smoke Movie');
const watched = item('movie-2', 'MOVIE', 'MOVIE', 'Watched Movie', { mediaViews: [{ position: 1800, duration: 6120 }] });
const series = item('series-1', 'SERIES', 'SERIES', 'Smoke Series', { fileName: 'Smoke Series', streamable: false });
const season = item('season-1', 'SEASON', 'SEASON', 'Smoke Season', {
    fileName: 'Season 1', streamable: false, media: { number: 1 },
    parent: { mediaFileId: 'series-1', mediaFileType: 'SERIES', title: 'Smoke Series' }
});
const recommended = item('movie-3', 'MOVIE', 'MOVIE', 'Recommended Movie');
const episode = (id, number, season) => item(id, 'EPISODE', 'EPISODE', `Smoke Episode ${id}`, {
    media: { number }, parent: { mediaFileId: `season-${season}`, mediaFileType: 'SEASON', number: season, title: 'Smoke Season',
        parent: { mediaFileId: 'series-1', mediaFileType: 'SERIES', title: 'Smoke Series' } }
});
const episodes = [episode('episode-1', 1, 1), episode('episode-2', 2, 1), episode('episode-3', 1, 2)];
const library = [movie, watched, series, season, recommended, ...episodes];

const listFor = ({ type, q }) => {
    const items = { MOVIES: [movie, watched], SERIES: [series], SEASONS: [season], FAVORITES: [movie], HISTORY: [watched, episodes[1]] }[
        type?.toUpperCase()] ?? [];
    return q ? items.filter(i => i.media.title.toLowerCase().includes(q.toLowerCase())) : items;
};

const contentTypes = {
    '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png', '.gif': 'image/gif',
    '.ico': 'image/x-icon'
};

async function handle(request, response) {
    const { pathname } = new URL(request.url, 'http://localhost');
    const route = `${request.method} ${pathname}`;
    const json = (body, headers = {}) =>
        response.writeHead(200, { 'Content-Type': 'application/json', ...headers }).end(JSON.stringify(body));
    const file = async name => {
        const content = await readFile(name); // before the headers, so a missing file can still become a 404
        response.writeHead(200, { 'Content-Type': contentTypes[path.extname(name)] ?? 'application/octet-stream' })
            .end(content);
    };

    if (route === 'GET /' || route.startsWith('GET /play/')) return file(indexHtml);
    if (route === 'GET /localmovie/v1/user/me') return json({ roles: [] });
    if (route === 'GET /localmovie/v1/media/recommendations') {
        return json([{ mediaFile: recommended, reason: 'Because you watched Smoke Movie' }]);
    }
    if (route === 'POST /localmovie/v1/media') {
        let body = '';
        for await (const chunk of request) body += chunk;
        const items = listFor(JSON.parse(body));
        return json(items, { Count: items.length });
    }
    // The player only has to request the stream. Never answering avoids shipping a sample video.
    if (route === 'GET /smoke-stream') return;

    const [, id, action] = pathname.match(/^\/localmovie\/v1\/media\/([^/]+)(\/.*)?$/) ?? [];
    const found = library.find(i => i.mediaFileId === id);
    if (request.method === 'GET' && found) {
        if (!action) return json(found);
        if (action === '/next') {
            const next = episodes[episodes.indexOf(found) + 1];
            return next ? json(next) : response.writeHead(204).end();
        }
        if (action === '/poster') return file(path.join(staticDir, 'noPicture.gif'));
        if (action === '/url/signed') {
            return json({
                stream: '/smoke-stream', streamContentType: 'video/mp4', poster: `/localmovie/v1/media/${id}/poster`,
                updatePosition: '/smoke-position?sig=x', subtitle: null
            });
        }
    }

    const asset = path.join(staticDir, path.normalize(pathname));
    if (request.method === 'GET' && asset.startsWith(staticDir + path.sep)) return file(asset);
    throw new Error(`No fake for ${route}`);
}

const server = createServer((request, response) =>
    handle(request, response).catch(() => response.writeHead(404).end()));
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
const baseUrl = `http://127.0.0.1:${server.address().port}`;

// --- Checks: each gets a fresh page, and fails on any browser error as well as on its own assertions ---

const visible = locator => locator.waitFor({ state: 'visible' });
const card = (page, title) => page.locator('.media-card', { hasText: title });
const category = (page, name) => page.getByRole('group', { name: 'Category selection' }).getByRole('button', { name }).click();

const checks = {
    'movie list renders': async page => {
        await page.goto(baseUrl);
        await visible(card(page, 'Smoke Movie'));
        await visible(card(page, 'Watched Movie'));
        assert.match(await card(page, 'Smoke Movie').textContent(), /1h 42m/, 'runtime is shown');
    },
    'search filters the list': async page => {
        await page.goto(baseUrl);
        await visible(card(page, 'Smoke Movie'));
        await page.locator('#media-search').fill('watched');
        await card(page, 'Smoke Movie').waitFor({ state: 'detached' });
        await visible(card(page, 'Watched Movie'));
        assert.equal(new URL(page.url()).searchParams.get('q'), 'watched');
    },
    'series opens its seasons': async page => {
        await page.goto(baseUrl);
        await category(page, 'Show TV series');
        await card(page, 'Smoke Series').click();
        await visible(card(page, 'Smoke Season'));
        await visible(page.locator('.breadcrumb-bar', { hasText: 'Smoke Series' }));
    },
    'favorites, history and recommendations render': async page => {
        await page.goto(baseUrl);
        await visible(card(page, 'Watched Movie'));
        await category(page, 'Show favorites');
        await card(page, 'Watched Movie').waitFor({ state: 'detached' });
        await visible(card(page, 'Smoke Movie'));
        await category(page, 'Show viewing history');
        await visible(page.locator('.history-card', { hasText: 'Watched Movie' }));
        await visible(page.locator('.history-card', { hasText: 'Smoke Series' }).getByText('Up next'));
        await category(page, 'Show personalized recommendations');
        await visible(page.locator('.recommendation-card', { hasText: 'Recommended Movie' }));
    },
    'continue watching is up to date after playing': async page => {
        await page.goto(`${baseUrl}/?type=history`);
        await page.locator('.history-card', { hasText: 'Watched Movie' }).click();
        await page.waitForURL('**/play/**');
        // The address changes before the player has loaded; going back before that never leaves the list
        await page.locator('.video-player video').waitFor({ state: 'attached' });
        const reloaded = page.waitForRequest(request => request.method() === 'POST' && request.postData()?.includes('istory'), { timeout: 5000 });
        await page.goBack();
        await reloaded;
        await visible(page.locator('.history-card', { hasText: 'Watched Movie' }));
    },
    'recommendations open from a direct link': async page => {
        await page.goto(`${baseUrl}/?type=recommendations`);
        await visible(page.locator('.recommendation-card', { hasText: 'Recommended Movie' }));
    },
    'detail dialog opens': async page => {
        await page.goto(baseUrl);
        await card(page, 'Smoke Movie').getByRole('button', { name: 'View details' }).click();
        const dialog = page.getByRole('dialog');
        await visible(dialog.getByText('Plot of Smoke Movie'));
        await visible(dialog.getByRole('button', { name: 'Play' }));
    },
    'player loads and requests the stream': async page => {
        await page.goto(baseUrl);
        const streamRequested = page.waitForRequest(`${baseUrl}/smoke-stream`);
        streamRequested.catch(() => {}); // reported by the await below
        await card(page, 'Smoke Movie').click();
        await page.waitForURL('**/play/movie-1');
        await page.locator('.video-player video').waitFor({ state: 'attached' });
        await streamRequested;
    },
    'autoplay offers the next episode': async page => {
        const title = page.locator('.next-episode-title');
        const finish = async id => {
            const nextLoaded = page.waitForResponse(`${baseUrl}/localmovie/v1/media/${id}/next`);
            await page.goto(`${baseUrl}/play/${id}`);
            await nextLoaded;
            const video = page.locator('.video-player video');
            await video.waitFor({ state: 'attached' });
            // The player starts listening for the end of the video shortly after it appears
            for (let i = 0; i < 15 && !await title.isVisible(); i++) {
                await video.dispatchEvent('ended');
                await page.waitForTimeout(100);
            }
        };
        await finish('episode-1');
        assert.match(await title.textContent(), /^E2 - /);
        await finish('episode-2');
        assert.match(await title.textContent(), /^S2 E1 - /, 'goes on with the next season');
        await finish('episode-3');
        assert.equal(await title.isVisible(), false, 'nothing after the last episode');
    },
    'player opens from a direct link': async page => {
        await page.goto(`${baseUrl}/play/movie-1`);
        await page.locator('.video-player video').waitFor({ state: 'attached' });
    }
};

async function run(browser, name, check) {
    const context = await browser.newContext();
    const page = await context.newPage();
    page.setDefaultTimeout(TIMEOUT_MS);
    const errors = [];
    page.on('pageerror', error => errors.push(`uncaught: ${error.message}`));
    page.on('console', message => message.type() === 'error' && errors.push(`console: ${message.text()}`));
    page.on('response', response => response.status() >= 400 &&
        errors.push(`HTTP ${response.status()}: ${response.request().method()} ${response.url()}`));
    // Third-party scripts (Google Cast) are stubbed so the result never depends on the internet.
    await page.route(url => url.origin !== baseUrl, route => route.fulfill({ contentType: 'text/javascript', body: '' }));

    try {
        await check(page).catch(error => errors.push(error.message));
        if (errors.length === 0) {
            console.log(`ok    ${name}`);
            return true;
        }
        console.log(`FAIL  ${name}\n${[...new Set(errors)].join('\n').replace(/^/gm, '      ')}`);
        await mkdir(outputDir, { recursive: true });
        await page.screenshot({ path: path.join(outputDir, `${name.replace(/\W+/g, '-')}.png`) })
            .catch(error => console.log(`      no screenshot: ${error.message}`));
        return false;
    } finally {
        await context.close();
    }
}

let failed = 0;
const browser = await chromium.launch({ channel: process.env.CHROME_CHANNEL });
try {
    for (const [name, check] of Object.entries(checks)) {
        if (!await run(browser, name, check)) failed++;
    }
} finally {
    await browser.close();
    server.closeAllConnections();
    server.close();
}
console.log(failed ? `${failed} of ${Object.keys(checks).length} UI checks failed` : 'All UI checks passed');
process.exitCode = failed ? 1 : 0;
