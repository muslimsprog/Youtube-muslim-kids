'use strict';
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const { test } = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');

const html = readFileSync(join(__dirname, '../../main/assets/iframe-player.html'), 'utf8');
const video = 'M7lc1UVf-VE';
const origin = 'https://org.naslnoor';
const playerScript = html.match(/<script>([\s\S]+?)<\/script>/)[1];

function load(start = 0, loadApi = true) {
  const iframe = {};
  const messages = [];
  const calls = [];
  const handlers = {};
  const api = { addEventListener: (event, callback) => { handlers[event] = callback; } };
  const document = {
    visibilityState: 'visible',
    getElementById: () => iframe,
    createElement: () => api,
    head: { appendChild: (element) => assert.equal(element, api) },
  };
  const player = {
    state: -1, url: `https://www.youtube.com/watch?v=${video}`,
    getPlayerState() { return this.state; },
    getVideoUrl() { return this.url; },
    getCurrentTime: () => 12,
    getDuration: () => 90,
    pauseVideo: () => calls.push('pause'),
    playVideo: () => calls.push('play'),
    seekTo: (seconds, allowSeekAhead) => calls.push(['seek', seconds, allowSeekAhead]),
    cueVideoById: (options) => calls.push(['cue', options.videoId, options.startSeconds]),
  };
  let events;
  let poll;
  let pageHide;
  const context = vm.createContext({
    URLSearchParams, document, location: { origin: 'null' },
    NoorPlayer: { postMessage: (message) => messages.push(JSON.parse(message)) },
    window: {
      setInterval: (callback) => { poll = callback; },
      addEventListener: (name, callback) => { if (name === 'pagehide') pageHide = callback; },
    },
    YT: { Player: function (_element, config) { events = config.events; return player; } },
  });
  vm.runInContext(playerScript.replace('__NOOR_CONFIG__', JSON.stringify({ video, start, language: 'fa', origin })), context);
  if (loadApi) context.onYouTubeIframeAPIReady();
  return { iframe, api, handlers, messages, calls, document, player, events, context, poll, pageHide };
}

test('loads one official privacy-enhanced player with origin and documented controls', () => {
  const { iframe, calls, events, player } = load(18);
  const url = new URL(iframe.src);
  assert.equal(url.origin, 'https://www.youtube-nocookie.com');
  assert.equal(url.pathname, `/embed/${video}`);
  assert.equal(url.searchParams.get('origin'), origin);
  for (const [key, value] of Object.entries({ enablejsapi: '1', rel: '0', autoplay: '0', controls: '1', fs: '1' })) {
    assert.equal(url.searchParams.get(key), value);
  }
  events.onReady({ target: player });
  assert.deepEqual(calls, [['cue', video, 18]]);
});

test('reports an official script failure without starting an unmonitored frame', () => {
  const { api, handlers, iframe, messages } = load(0, false);
  assert.equal(api.src, 'https://www.youtube.com/iframe_api');
  assert.equal(iframe.src, undefined);
  handlers.error();
  assert.deepEqual(messages, [{ event: 'loadFailed' }]);
});

test('requests the approved video again when the ready player has no video', () => {
  const { events, calls, messages, player } = load();
  player.url = '';
  events.onReady({ target: player });
  assert.deepEqual(calls, [['cue', video, 0]]);
  assert.equal(messages[0].event, 'ready');
  events.onStateChange({ data: 5 });
  assert.equal(messages.at(-1).state, 5);
});

test('forwards player changes and errors for native revalidation', () => {
  const { events, messages, player, poll, context, document, calls, pageHide } = load();
  events.onReady({ target: player });
  events.onStateChange({ data: 1 });
  assert.deepEqual(messages.at(-1), { event: 'sample', state: 1, url: player.url, seconds: 12, duration: 90 });
  player.state = 1;
  player.url = 'https://www.youtube.com/watch?v=abcdefghijk';
  poll();
  assert.equal(messages.at(-1).url, player.url);
  events.onError({ data: 153 });
  assert.deepEqual(messages.at(-1), { event: 'error', code: 153 });
  events.onAutoplayBlocked();
  assert.deepEqual(messages.at(-1), { event: 'autoplayBlocked' });

  document.visibilityState = 'hidden';
  context.requestPlay(player.url);
  assert.deepEqual(calls, []);
  document.visibilityState = 'visible';
  context.requestPlay(`https://www.youtube.com/watch?v=${video}`);
  assert.deepEqual(calls, [], 'an old URL cannot start the newly selected video');
  context.requestPlay(player.url);
  context.requestPause();
  pageHide();
  assert.deepEqual(calls, ['play', 'pause', 'pause']);
});


test('remote seek is limited to the visible selected video and ten-second steps', () => {
  const { calls, events, player, context, document } = load();
  events.onReady({ target: player });
  context.requestSeek(player.url, -10);
  context.requestSeek(player.url, 10);
  context.requestSeek(player.url, 15);
  context.requestSeek('https://www.youtube.com/watch?v=abcdefghijk', 10);
  document.visibilityState = 'hidden';
  context.requestSeek(player.url, 10);
  assert.deepEqual(calls, [['seek', 2, true], ['seek', 22, true]]);
});
