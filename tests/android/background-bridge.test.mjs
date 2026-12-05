import { test } from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import fs from 'node:fs';

const script = fs.readFileSync(new URL('../../android/app/src/main/assets/background-player.js', import.meta.url), 'utf8');
function fixture() {
  const events = new Map();
  const messages = [];
  class Video {
    currentTime = 42;
    duration = 500;
    playbackRate = 1;
    paused = false;
    ended = false;
    readyState = 1;
    currentSrc = 'blob:local-video';
    play() { this.paused = false; return Promise.resolve(); }
    pause() { this.paused = true; }
    dispatchEvent() {}
  }
  const video = new Video();
  const location = new URL('https://example.com/player?id=12&source=wujin&episode=1');
  const context = { URL, URLSearchParams, JSON, Number, Math, Event, location, HTMLVideoElement: Video,
    performance: { now: () => 5000 }, navigator: { userAgent: 'test' },
    localStorage: { getItem: () => null },
    document: { title: 'test', addEventListener: (name, listener) => events.set(name, listener), querySelector: () => video },
    NetFlicksBackground: { postMessage: message => messages.push(JSON.parse(message)) },
    fetch: async url => String(url).startsWith('/api/proxy?') ? {
      ok: true,
      headers: { get: () => 'application/vnd.apple.mpegurl' },
      clone: () => ({ text: async () => '#EXTM3U\n#EXTINF:4,\nsegment.ts\n#EXT-X-ENDLIST' })
    } : ({ clone: () => ({ json: async () => ({ success: true, data: {
      vod_name: 'Series', episodes: [{ name: 'One', url: 'https://a.test/1.m3u8' }, { name: 'Two', url: 'https://a.test/2.m3u8' }]
    } }) }) }),
  };
  context.window = context;
  context.top = context;
  vm.runInNewContext(script, context);
  return { context, video, messages, emit: name => events.get(name)({ target: video }) };
}

test('captures the selected episode and paused state', async () => {
  const f = fixture();
  await f.context.fetch('/api/detail?id=12&source=wujin');
  await Promise.resolve();
  f.emit('play');
  assert.equal(f.messages.at(-1).url, 'https://a.test/2.m3u8');
  assert.equal(f.messages.at(-1).position, 42000);
  f.video.paused = true;
  f.emit('pause');
  assert.equal(f.messages.at(-1).playing, false);
});

test('ignores details fetched for alternative sources', async () => {
  const f = fixture();
  await f.context.fetch('/api/detail', { body: JSON.stringify({ id: 18, source: { id: 'other' } }) });
  await Promise.resolve();
  f.emit('play');
  assert.equal(f.messages.length, 0);
});

test('hands off the actual HLS proxy URL for a blob-backed video', async () => {
  const f = fixture();
  const proxy = '/api/proxy?url=https%3A%2F%2Fa.test%2Fstream';
  await f.context.fetch(proxy);
  await Promise.resolve();
  f.emit('play');
  assert.equal(f.messages.at(-1).url, 'https://example.com' + proxy);
  assert.equal(f.messages.at(-1).hls, true);
  f.context.location.searchParams.set('episode', '2');
  const previousCount = f.messages.length;
  f.emit('play');
  assert.equal(f.messages.length, previousCount);
});

test('restores the native position, speed and notification pause', () => {
  const f = fixture();
  f.context.__netflicksRestore({ position: 120000, playing: false, speed: 1.25 });
  assert.equal(f.video.currentTime, 120);
  assert.equal(f.video.paused, true);
  assert.equal(f.video.playbackRate, 1.25);
});
