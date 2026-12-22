#!/usr/bin/env node
// Live end-to-end test of the desktop app: launches Electron (or the packaged AnimeStream.exe
// with AS_EXE=<path>), drives it through the Chrome DevTools Protocol and checks the real
// flows: home rows, search, keyboard navigation, detail, editions, quality dialog, 1080p
// playback, pause/seek, resume, "La mia lista", settings and delete.
// It talks to the live AnimeUnity API and streams a few seconds of video.

import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const desktopDir = path.resolve(here, '..');
const packaged = process.env.AS_EXE || null;
const electronExe = packaged || path.join(desktopDir, 'node_modules', 'electron', 'dist', 'electron.exe');
const profile = path.join(os.tmpdir(), 'animestream-e2e-profile');
const shotsDir = path.join(os.tmpdir(), 'animestream-e2e');
const PORT = '9224';

const results = [];
function check(name, ok, extra = '') {
  results.push({ name, ok: !!ok, extra });
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${name}${extra ? '  — ' + extra : ''}`);
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

fs.rmSync(profile, { recursive: true, force: true });
fs.mkdirSync(shotsDir, { recursive: true });

const launchArgs = packaged
  ? [`--remote-debugging-port=${PORT}`, `--user-data-dir=${profile}`]
  : ['.', `--remote-debugging-port=${PORT}`, `--user-data-dir=${profile}`];
const child = spawn(electronExe, launchArgs, {
  cwd: packaged ? path.dirname(electronExe) : desktopDir,
  stdio: 'ignore',
  windowsHide: false,
});

async function getTarget() {
  for (let i = 0; i < 80; i++) {
    try {
      const list = await (await fetch(`http://127.0.0.1:${PORT}/json`)).json();
      const page = list.find((t) => t.type === 'page' && t.url.includes('index.html'));
      if (page) return page;
    } catch (e) { /* not ready */ }
    await sleep(250);
  }
  throw new Error('CDP target not found');
}

let ws;
let nextId = 1;
const pending = new Map();
function send(method, params = {}) {
  return new Promise((resolve, reject) => {
    const id = nextId++;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
}
async function evaluate(expression) {
  const res = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
  if (res.exceptionDetails) throw new Error('eval failed: ' + JSON.stringify(res.exceptionDetails.exception || res.exceptionDetails));
  return res.result ? res.result.value : undefined;
}
const KEYMAP = {
  ArrowLeft: { code: 'ArrowLeft', key: 'ArrowLeft', vk: 37 },
  ArrowUp: { code: 'ArrowUp', key: 'ArrowUp', vk: 38 },
  ArrowRight: { code: 'ArrowRight', key: 'ArrowRight', vk: 39 },
  ArrowDown: { code: 'ArrowDown', key: 'ArrowDown', vk: 40 },
  Enter: { code: 'Enter', key: 'Enter', vk: 13, text: '\r' },
  Escape: { code: 'Escape', key: 'Escape', vk: 27 },
  Space: { code: 'Space', key: ' ', vk: 32, text: ' ' },
  Delete: { code: 'Delete', key: 'Delete', vk: 46 },
};
async function key(name) {
  const k = KEYMAP[name];
  const down = { type: k.text ? 'keyDown' : 'rawKeyDown', key: k.key, code: k.code, windowsVirtualKeyCode: k.vk, nativeVirtualKeyCode: k.vk };
  if (k.text) down.text = k.text;
  await send('Input.dispatchKeyEvent', down);
  await send('Input.dispatchKeyEvent', { type: 'keyUp', key: k.key, code: k.code, windowsVirtualKeyCode: k.vk, nativeVirtualKeyCode: k.vk });
  await sleep(180);
}
async function typeText(text) {
  await send('Input.insertText', { text });
  await sleep(120);
}
async function clickSelector(selector) {
  const rect = JSON.parse(await evaluate(`(function(){var r=document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect();return JSON.stringify({x:r.left+r.width/2,y:r.top+r.height/2})})()`));
  await send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: rect.x, y: rect.y });
  await send('Input.dispatchMouseEvent', { type: 'mousePressed', x: rect.x, y: rect.y, button: 'left', clickCount: 1 });
  await send('Input.dispatchMouseEvent', { type: 'mouseReleased', x: rect.x, y: rect.y, button: 'left', clickCount: 1 });
  await sleep(180);
}
async function dragSelector(selector, fromRatio, toRatio) {
  const rect = JSON.parse(await evaluate(`(function(){var r=document.querySelector(${JSON.stringify(selector)}).getBoundingClientRect();return JSON.stringify({left:r.left,width:r.width,y:r.top+r.height/2})})()`));
  const startX = rect.left + rect.width * fromRatio;
  const endX = rect.left + rect.width * toRatio;
  await send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: startX, y: rect.y });
  await send('Input.dispatchMouseEvent', { type: 'mousePressed', x: startX, y: rect.y, button: 'left', buttons: 1, clickCount: 1 });
  await send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: endX, y: rect.y, button: 'left', buttons: 1 });
  await send('Input.dispatchMouseEvent', { type: 'mouseReleased', x: endX, y: rect.y, button: 'left', buttons: 0, clickCount: 1 });
  await sleep(250);
}
async function shot(name) {
  const res = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(path.join(shotsDir, name), Buffer.from(res.data, 'base64'));
}
async function waitFor(expr, timeoutMs = 20000, label = expr) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    try { if (await evaluate(expr)) return true; } catch (e) { /* retry */ }
    await sleep(250);
  }
  console.log('TIMEOUT waiting for:', label);
  return false;
}

try {
  const target = await getTarget();
  ws = new WebSocket(target.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => {
    ws.addEventListener('open', resolve, { once: true });
    ws.addEventListener('error', reject, { once: true });
  });
  ws.addEventListener('message', (ev) => {
    const msg = JSON.parse(ev.data);
    if (msg.id && pending.has(msg.id)) {
      const { resolve, reject } = pending.get(msg.id);
      pending.delete(msg.id);
      if (msg.error) reject(new Error(JSON.stringify(msg.error))); else resolve(msg.result);
    }
  });

  // 1. HOME
  const homeReady = await waitFor(`document.querySelectorAll('#homeRows .card').length >= 60 && document.querySelector('#heroTitle').textContent !== 'Caricamento…'`, 30000, 'home rows loaded');
  check('home rows loaded from AnimeUnity', homeReady, await evaluate(`JSON.stringify(Array.from(document.querySelectorAll('#homeRows .row')).map(r => r.querySelectorAll('.card').length))`));
  check('hero shows a title and metadata', await evaluate(`document.querySelector('#heroTitle').textContent.length > 1 && document.querySelector('#heroMeta').textContent.includes('·')`), await evaluate(`document.querySelector('#heroTitle').textContent + ' | ' + document.querySelector('#heroMeta').textContent`));
  check('initial focus on "Guarda ora"', (await evaluate(`document.activeElement && document.activeElement.id`)) === 'heroWatch');
  await shot('e2e-01-home.png');
  const firstRow = '#homeRows .row';
  const rowRightArrow = '#homeRows .row-arrow[data-direction="1"]';
  await evaluate(`document.querySelector(${JSON.stringify(firstRow)}).scrollLeft = 0`);
  await evaluate(`document.querySelector(${JSON.stringify(rowRightArrow)}).click()`);
  const rowScrolledByArrow = await waitFor(`document.querySelector(${JSON.stringify(firstRow)}).scrollLeft > 0`, 3000, 'home row arrow');
  check('Home anime rows move with the side arrows', rowScrolledByArrow);
  await evaluate(`document.querySelector(${JSON.stringify(firstRow)}).scrollLeft = 0; document.querySelector('#homeScroll').scrollTop = 0`);
  const rowRect = JSON.parse(await evaluate(`(function(){var r=document.querySelector(${JSON.stringify(firstRow)}).getBoundingClientRect();return JSON.stringify({x:r.left+r.width/2,y:r.top+r.height/2})})()`));
  await send('Input.dispatchMouseEvent', { type: 'mouseWheel', x: rowRect.x, y: rowRect.y, deltaY: 460, deltaX: 0 });
  await sleep(300);
  const pageScrolledFromRow = await evaluate(`document.querySelector('#homeScroll').scrollTop > 0 && document.querySelector(${JSON.stringify(firstRow)}).scrollLeft === 0`);
  check('Mouse wheel over an anime row scrolls the Home page vertically', pageScrolledFromRow);
  await evaluate(`document.querySelector('#homeScroll').scrollTop = 0`);

  // 2. SEARCH via keyboard
  await evaluate(`document.querySelector('.nav[data-tab="search"]').click()`);
  await sleep(400);
  check('search input focused after opening tab', (await evaluate(`document.activeElement && document.activeElement.id`)) === 'searchInput');
  await typeText('jujutsu kaisen');
  await key('Enter');
  const searchDone = await waitFor(`document.querySelectorAll('#searchGrid .card').length > 0 && /risultati|Nessun/.test(document.querySelector('#searchStatus').textContent)`, 20000, 'search results');
  check('search returns results', searchDone, await evaluate(`document.querySelector('#searchStatus').textContent + ' · cards=' + document.querySelectorAll('#searchGrid .card').length`));
  await shot('e2e-02-search.png');

  await key('ArrowDown');
  const chipFocus = await evaluate(`document.activeElement && document.activeElement.className`);
  check('ArrowDown from input reaches filter chips', String(chipFocus).includes('chip'), String(chipFocus));
  await key('ArrowDown');
  const cardFocus = await evaluate(`document.activeElement && document.activeElement.className`);
  check('ArrowDown reaches result cards', String(cardFocus).includes('card'), String(cardFocus));

  // 3. DETAIL
  await key('Enter');
  const detailReady = await waitFor(`!document.querySelector('#view-detail').classList.contains('hidden') && document.querySelectorAll('#epGrid .ep').length > 0`, 25000, 'detail episodes');
  const detailTitle = await evaluate(`document.querySelector('#detailTitle').textContent`);
  check('detail opens with episodes', detailReady && /jujutsu/i.test(detailTitle), `${detailTitle} · eps=${await evaluate(`document.querySelectorAll('#epGrid .ep').length`)}`);
  check('detail has a visible back button', await evaluate(`!!document.querySelector('#detailBack') && document.querySelector('#detailBack').textContent.includes('Indietro')`));
  check('edition chips shown for a DUB+SUB anime', await evaluate(`!document.querySelector('#detailChipDub').classList.contains('hidden') && !document.querySelector('#detailChipSub').classList.contains('hidden') && document.querySelector('#detailChipDub').classList.contains('selected') && document.querySelector('#detailChipDub').getAttribute('aria-pressed') === 'true'`));
  check('episode filters and number search are available', await evaluate(`document.querySelectorAll('#episodeFilters [data-episode-filter]').length === 3 && !!document.querySelector('#episodeSearch')`));
  await evaluate(`(function(){var i=document.querySelector('#episodeSearch');i.value='1';i.dispatchEvent(new Event('input',{bubbles:true}))})()`);
  check('episode search filters by number while typing', await evaluate(`document.querySelectorAll('#epGrid .ep').length > 0 && Array.from(document.querySelectorAll('#epGrid .ep-num')).every(e => e.textContent.includes('1'))`));
  await evaluate(`(function(){var i=document.querySelector('#episodeSearch');i.value='';i.dispatchEvent(new Event('input',{bubbles:true}))})()`);
  await shot('e2e-03-detail.png');

  await clickSelector('#detailChipSub');
  await sleep(200);
  check('SUB edition visibly selects and shows JPN tracks', await evaluate(`document.querySelector('#detailChipSub').getAttribute('aria-pressed') === 'true' && document.querySelector('#epGrid .ep') && document.querySelector('#epGrid .ep').textContent.includes('JPN')`), await evaluate(`document.querySelector('#epGrid .ep') ? document.querySelector('#epGrid .ep').textContent : ''`));
  await clickSelector('#detailChipDub');
  await sleep(200);
  check('DUB edition visibly selects and shows ITA tracks', await evaluate(`document.querySelector('#detailChipDub').getAttribute('aria-pressed') === 'true' && document.querySelector('#epGrid .ep') && document.querySelector('#epGrid .ep').textContent.includes('ITA')`), await evaluate(`document.querySelector('#epGrid .ep') ? document.querySelector('#epGrid .ep').textContent : ''`));

  // 4. QUALITY DIALOG + PLAY
  await evaluate(`document.querySelector('#detailWatch').focus()`);
  await key('Enter');
  const dialogShown = await waitFor(`!document.querySelector('#dialog').classList.contains('hidden') && document.querySelectorAll('.dialog-item').length >= 2`, 15000, 'quality dialog');
  check('quality dialog lists renditions + Annulla', dialogShown, await evaluate(`JSON.stringify(Array.from(document.querySelectorAll('.dialog-item')).map(b => b.textContent))`));
  check('preferred quality focused first', await evaluate(`document.activeElement && document.activeElement.textContent`), await evaluate(`(document.activeElement && document.activeElement.textContent) || ''`));
  await shot('e2e-04-dialog.png');

  await evaluate(`window.__aniskipTestLoaded = false; AS.api.fetchSkipTimes = async () => { window.__aniskipTestLoaded = true; return [{type:'op',startMs:120000,endMs:130000}]; }`);
  await key('Enter');
  const playerReady = await waitFor(`!document.querySelector('#player').classList.contains('hidden') && (function(){ var v = document.querySelector('#video'); return v.readyState >= 2 && v.videoWidth > 0; })()`, 30000, 'player ready');
  check('player starts and video has dimensions', playerReady);
  check('volume slider is hidden and mute control has no emoji', await evaluate(`document.querySelector('#volumeSlider').getBoundingClientRect().width === 0 && !document.querySelector('#btnMute').textContent.trim()`));
  const muteButtonRect = JSON.parse(await evaluate(`(function(){var r=document.querySelector('#btnMute').getBoundingClientRect();return JSON.stringify({x:r.left+r.width/2,y:r.top+r.height/2})})()`));
  await send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: muteButtonRect.x, y: muteButtonRect.y });
  await sleep(250);
  check('volume slider appears on hover', await evaluate(`document.querySelector('#volumeSlider').getBoundingClientRect().width > 40`));
  const skipInitiallyHidden = await waitFor(`window.__aniskipTestLoaded && document.querySelector('#btnFloatingSkip').classList.contains('hidden')`, 5000, 'AniSkip hidden before interval');
  check('AniSkip stays hidden before the interval without a countdown', skipInitiallyHidden);
  await evaluate(`(function(){var v=document.querySelector('#video');v.currentTime=120;v.dispatchEvent(new Event('timeupdate'))})()`);
  const skipReady = await waitFor(`!document.querySelector('#btnFloatingSkip').classList.contains('hidden')`, 5000, 'AniSkip button');
  check('AniSkip appears only inside the intro interval', skipReady && await evaluate(`document.querySelector('#btnFloatingSkip').textContent === 'Salta Sigla'`));
  if (skipReady) {
    await clickSelector('#btnFloatingSkip');
    check('AniSkip button seeks past the intro', await waitFor(`document.querySelector('#video').currentTime >= 129`, 3000, 'skip seek'));
  }
  await evaluate(`(function(){var s=document.querySelector('#volumeSlider');s.value='0.42';s.dispatchEvent(new Event('input',{bubbles:true}))})()`);
  check('player volume slider changes audio level', await evaluate(`Math.abs(document.querySelector('#video').volume - 0.42) < 0.02`));
  await clickSelector('#btnMute');
  check('player mute button toggles audio', await evaluate(`document.querySelector('#video').muted`));
  await clickSelector('#btnMute');
  check('player unmutes at the previous volume', await evaluate(`!document.querySelector('#video').muted && Math.abs(document.querySelector('#video').volume - 0.42) < 0.02`));
  check('player shows a fullscreen button beside quality', await evaluate(`!!document.querySelector('#btnFullscreen') && document.querySelector('#btnFullscreen').getAttribute('aria-label') === 'Schermo intero'`));
  await clickSelector('#btnFullscreen');
  const fullscreenEntered = await waitFor(`document.fullscreenElement === document.querySelector('#player') && document.querySelector('#btnFullscreen').getAttribute('aria-pressed') === 'true'`, 5000, 'enter fullscreen');
  check('fullscreen button enters fullscreen', fullscreenEntered);
  if (fullscreenEntered) {
    await clickSelector('#btnFullscreen');
    const fullscreenExited = await waitFor(`!document.fullscreenElement && document.querySelector('#btnFullscreen').getAttribute('aria-pressed') === 'false'`, 5000, 'exit fullscreen');
    check('fullscreen button exits fullscreen', fullscreenExited);
  }
  await clickSelector('#btnFullscreen');
  const fullscreenReadyToLeave = await waitFor(`document.fullscreenElement === document.querySelector('#player')`, 5000, 'fullscreen before leaving player');
  check('player can be left while fullscreen', fullscreenReadyToLeave);
  const durationBeforeDrag = await evaluate(`document.querySelector('#video').duration`);
  await dragSelector('#seekBar', 0.1, 0.22);
  const draggedTo = await evaluate(`document.querySelector('#video').currentTime`);
  check('player seek bar follows mouse drag', draggedTo > durationBeforeDrag * 0.19 && draggedTo < durationBeforeDrag * 0.25, `duration=${durationBeforeDrag.toFixed(1)} draggedTo=${draggedTo.toFixed(1)}`);
  await send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: 700, y: 380 });
  check('player cursor appears while moving over the video', await evaluate(`document.querySelector('#player').classList.contains('ui-visible')`));
  await sleep(700);
  await send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: 740, y: 400 });
  check('cursor stays visible during movement', await evaluate(`document.querySelector('#player').classList.contains('ui-visible')`));
  await sleep(1700);
  check('cursor hides after remaining still', !(await evaluate(`document.querySelector('#player').classList.contains('ui-visible')`)));
  await sleep(4000);
  const playState = await evaluate(`(function(){ var v = document.querySelector('#video'); return { t: v.currentTime, paused: v.paused, dur: v.duration, w: v.videoWidth, h: v.videoHeight, err: v.error ? v.error.code : null }; })()`);
  check('video is actually playing (time advances, no error)', playState && !playState.paused && playState.t > 1 && playState.err === null, JSON.stringify(playState));
  await shot('e2e-05-player.png');

  // 5. PLAYER KEYS
  await key('Space');
  check('Space pauses', (await evaluate(`document.querySelector('#video').paused`)) === true);
  const t0 = await evaluate(`document.querySelector('#video').currentTime`);
  await key('ArrowRight');
  const t1 = await evaluate(`document.querySelector('#video').currentTime`);
  check('ArrowRight seeks +10s', t1 - t0 >= 9 && t1 - t0 <= 12, `t0=${t0.toFixed(1)} t1=${t1.toFixed(1)}`);
  await key('Space');
  await sleep(700);
  check('Space resumes', (await evaluate(`document.querySelector('#video').paused`)) === false);
  await sleep(2500);
  const savedPos = await evaluate(`document.querySelector('#video').currentTime`);

  // 6. Player back button -> detail marked in progress
  await clickSelector('#btnPlayerBack');
  const playerClosed = await waitFor(`document.querySelector('#player').classList.contains('hidden') && !document.querySelector('#view-detail').classList.contains('hidden') && !document.fullscreenElement`, 8000, 'back to detail');
  check('leaving fullscreen player restores the detail page', playerClosed);
  await sleep(600);
  const marks = await evaluate(`Array.from(document.querySelectorAll('#epGrid .ep')).slice(0,2).map(e => e.textContent)`);
  check('detail marks episode as in progress', marks.some((m) => m.includes('▶')), JSON.stringify(marks));
  await shot('e2e-06-detail-after.png');
  await evaluate(`document.querySelector('#detailBack').click()`);
  const detailClosed = await waitFor(`document.querySelector('#view-detail').classList.contains('hidden') && !document.querySelector('#view-search').classList.contains('hidden')`, 5000, 'detail back button');
  check('detail back button returns to the previous tab', detailClosed);

  // 7. HOME continue row
  await evaluate(`document.querySelector('.nav[data-tab="home"]').click()`);
  await sleep(1200);
  const homeBeforeWheel = await evaluate(`document.querySelector('#homeScroll').scrollTop`);
  const homeHasVerticalOverflow = await evaluate(`document.querySelector('#homeScroll').scrollHeight > document.querySelector('#homeScroll').clientHeight`);
  if (homeHasVerticalOverflow) {
    await send('Input.dispatchMouseEvent', { type: 'mouseWheel', x: 1000, y: 350, deltaY: 520, deltaX: 0 });
    await sleep(300);
  }
  const homeAfterWheel = await evaluate(`document.querySelector('#homeScroll').scrollTop`);
  check('mouse wheel scrolls the home after leaving the player', !homeHasVerticalOverflow || homeAfterWheel > homeBeforeWheel, `before=${homeBeforeWheel} after=${homeAfterWheel}`);
  const contObj = JSON.parse(await evaluate(`JSON.stringify({ count: document.querySelectorAll('#continueTrack .cont-card').length, text: document.querySelector('#continueTrack .cont-card') ? document.querySelector('#continueTrack .cont-card').textContent.replace(/\\s+/g, ' ').trim().slice(0, 80) : '' })`));
  check('home "Continua a guardare" has the entry', contObj.count === 1 && /jujutsu/i.test(contObj.text), contObj.text);
  await shot('e2e-07-home-continue.png');

  // 8. RESUME seeks back near the saved position
  await evaluate(`document.querySelector('#continueTrack .cont-card').click()`);
  const resumeReady = await waitFor(`!document.querySelector('#player').classList.contains('hidden') && (function(){ var v = document.querySelector('#video'); return v.readyState >= 2 && v.videoWidth > 0; })()`, 30000, 'resume player ready');
  check('resume reopens the player', resumeReady);
  await sleep(2500);
  const resumePos = await evaluate(`document.querySelector('#video').currentTime`);
  check('resume seeks to the saved position', resumePos >= savedPos - 2.5, `saved=${savedPos.toFixed(1)} resume=${resumePos.toFixed(1)}`);
  await key('Escape');
  await sleep(900);

  // 9. LIST
  await evaluate(`document.querySelector('.nav[data-tab="list"]').click()`);
  await sleep(900);
  check('"La mia lista" highlights the next episode to resume', (await evaluate(`document.querySelectorAll('#listFeaturedWrap .library-featured').length`)) === 1, await evaluate(`document.querySelector('#listFeaturedWrap').textContent.replace(/\\s+/g, ' ').trim().slice(0, 90)`));
  await shot('e2e-08-list.png');

  // 10. SETTINGS + DELETE from list
  await evaluate(`document.querySelector('.nav[data-tab="settings"]').click()`);
  await sleep(700);
  const info = await evaluate(`document.querySelector('#infoText').textContent`);
  check('settings shows info and version', /Versione 1\.9\.0/.test(info) && /AnimeUnity/.test(info), info.split('\n')[0]);
  await evaluate(`document.querySelector('.nav[data-tab="list"]').click()`);
  await sleep(700);
  await evaluate(`document.querySelector('#listFeaturedWrap .feature-resume').focus()`);
  await key('Delete');
  const removeDialog = await waitFor(`!document.querySelector('#dialog').classList.contains('hidden') && Array.from(document.querySelectorAll('.dialog-item')).some(b => b.textContent.includes('Rimuovi da'))`, 5000, 'continue remove dialog');
  check('Delete opens the continue management menu', removeDialog);
  if (removeDialog) {
    await evaluate(`Array.from(document.querySelectorAll('.dialog-item')).find(b => b.textContent.includes('Rimuovi da')).click()`);
  }
  await sleep(800);
  check('Delete removes the continue entry', (await evaluate(`document.querySelectorAll('#listFeaturedWrap .library-featured').length`)) === 0);
  await shot('e2e-09-empty-list.png');

  const failed = results.filter((r) => !r.ok);
  console.log(`\nSUMMARY: ${results.length - failed.length}/${results.length} passed (screenshots in ${shotsDir})`);
  if (failed.length) { console.log('FAILED:', failed.map((f) => f.name).join('; ')); process.exitCode = 1; }
} catch (e) {
  console.error('E2E ERROR:', e && e.stack ? e.stack : e);
  process.exitCode = 1;
} finally {
  try { if (ws) ws.close(); } catch (e) { /* ignore */ }
  await sleep(200);
  spawnSync('taskkill', ['/PID', String(child.pid), '/T', '/F'], { stdio: 'ignore' });
  await sleep(300);
  process.exit(process.exitCode || 0);
}
