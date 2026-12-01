import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {test} from 'node:test';
import vm from 'node:vm';

const asset = readFileSync(new URL('../app/src/main/assets/youtube-subtitles.js', import.meta.url), 'utf8');
const videoId = 'A1234567890';
const otherId = 'B1234567890';
const watch = id => 'https://m.youtube.com/watch?v=' + id;
const tick = () => new Promise(resolve => setImmediate(resolve));
const json3 = cues => JSON.stringify({events:cues.map(([tStartMs, dDurationMs, text]) =>
  ({tStartMs, dDurationMs, segs:[{utf8:text}]}))});
function track(lang, kind = '', id = videoId) {
  return {languageCode:lang, kind, vssId:(kind === 'asr' ? 'a.' : '.') + lang,
    baseUrl:'https://m.youtube.com/api/timedtext?v=' + id + '&lang=' + lang + '&kind=' + kind};
}

class Element extends EventTarget {
  children = [];
  attributes = new Map();
  style = {};
  textContent = '';
  parentNode = null;
  appendChild(el) { el.parentNode = this; this.children.push(el); }
  remove() {
    if (this.parentNode) this.parentNode.children = this.parentNode.children.filter(el => el !== this);
    this.parentNode = null;
  }
  setAttribute(k,v) { this.attributes.set(k,v); }
  removeAttribute(k) { this.attributes.delete(k); }
}

function fixture(tracks, payload) {
  const window = new EventTarget();
  window.top = window;
  const location = {href:watch(videoId)};
  const video = Object.assign(new Element(), {currentTime:0, paused:true, textTracks:[]});
  const player = new Element();
  const clock = {now:0};
  player.cc = '';
  player.classList = {contains:() => false};
  player.querySelector = name => name === 'video' ? video : null;
  player.querySelectorAll = () => player.cc ? [{textContent:player.cc, getClientRects:() => [1]}] : [];
  player.getOption = () => player.selected;
  const document = {getElementById:name => name === 'movie_player' ? player : null,
    createElement:() => new Element(), querySelectorAll:() => []};
  const reads = [];
  const fetch = async rawUrl => {
    const url = new URL(rawUrl);
    reads.push(url);
    const result = typeof payload === 'function' ? await payload(url) : payload;
    return {ok:true, text:async () => result};
  };
  const setTracks = (id, next) => {
    window.ytInitialPlayerResponse = {videoDetails:{videoId:id},
      captions:{playerCaptionsTracklistRenderer:{captionTracks:next}}};
  };
  setTracks(videoId, tracks);
  vm.runInNewContext(asset, {window, location, document, URL, fetch,
    performance:{now:() => clock.now}, getComputedStyle:() => ({visibility:'visible'})});
  const api = window.__omsYoutubeSubtitles;
  return {api, video, player, document, window, location, clock, reads, setTracks,
    poll:() => api.poll('s1'), overlay:() => player.children.find(el => el.id === 'oms-youtube-subtitles')};
}

test('playback uses all JSON3 cues, half-open times, current clock and ID-aligned translations', async () => {
  const cues = [[1800,200,'Next.'], [0,125,'Why?'], [0,125,'Now!'], [2900,1200,'Overlap.'], [3400,99,'Tiny.']];
  for (let i=0; i<510; i++) cues.push([5000 + i*2000, 1000, 'Sentence ' + i]);
  const f = fixture([track('en', 'asr')], json3(cues));
  assert.equal(f.poll().status, 'ended');
  assert.equal(f.reads.length, 0);
  assert.equal(f.api.start('s1', videoId), true);
  await tick();
  const first = f.poll();
  assert.equal(first.text, 'Why? Now!');
  assert.equal(first.languageCode, 'en');
  assert.equal(first.batch.length, 3);
  assert.deepEqual(Array.from(first.batch, c => c.text), ['Why? Now!', 'Next.', 'Overlap.']);
  assert.equal(f.api.apply('s1', first.trackKey, {c2:'交叠。', c1:'下一句。', c0:'为什么？现在！'}), true);
  assert.equal(f.poll().translation, '为什么？现在！');
  assert.equal(f.overlay().children[2].textContent, '为什么？现在！');
  assert.match(f.overlay().style.cssText, /pointer-events:none/);
  f.video.currentTime = 0.125;
  f.video.dispatchEvent(new Event('timeupdate'));
  assert.equal(f.overlay(), undefined);
  assert.equal(f.poll().text, '');
  f.video.currentTime = 1.8;
  assert.equal(f.poll().translation, '下一句。');
  f.video.currentTime = 3.5;
  assert.equal(f.poll().text, ''); // overlap must not resurrect the previous cue
  f.video.currentTime = 5 + 509*2;
  f.video.dispatchEvent(new Event('seeking'));
  assert.equal(f.overlay().children[1].textContent, 'Sentence 509');
  assert.equal(f.poll().translation, '');
  assert.equal(f.poll().batch.length, 1);
  assert.equal(f.reads.length, 1);
});

test('switching track/video prevents stale translations and pending fetches from painting', async () => {
  let resolveChinese;
  const pending = new Promise(resolve => { resolveChinese = resolve; });
  const en = track('en'), zh = track('zh-Hans'), asr = track('en', 'asr');
  const f = fixture([zh, asr, en], url => url.searchParams.get('lang') === 'en' ? json3([[0,2000,'Hi.']]) : pending);
  f.api.start('s1', videoId);
  await tick();
  assert.equal(f.reads[0].searchParams.get('kind'), ''); // manual in original ASR language
  const first = f.poll();
  f.player.selected = zh;
  assert.equal(f.poll().status, 'waiting');
  assert.equal(f.api.apply('s1', first.trackKey, {c0:'旧句'}), false);
  f.player.selected = en;
  f.poll();
  await tick();
  resolveChinese(json3([[0,2000,'中文。']]));
  await tick();
  assert.equal(f.poll().text,'Hi.');
  assert.notEqual(f.poll().trackKey, first.trackKey);
  f.player.selected = zh;
  f.poll();
  await tick();
  assert.equal(f.poll().text,'中文。');
  assert.equal(f.poll().batch.length, 0);
  f.location.href = watch(otherId);
  assert.equal(f.poll().status, 'ended');
  assert.equal(f.overlay(), undefined);
  f.setTracks(otherId, [track('en', '', otherId)]);
  assert.equal(f.api.start('s2', otherId), true);
  await tick();
  assert.equal(f.api.apply('s1', first.trackKey, {c0:'旧句'}), false);
  assert.equal(f.api.stop('s1'), false);
  assert.equal(f.api.poll('s2').translation, '');
  assert.equal(f.api.stop('s2'), true);
  assert.equal(f.player.attributes.has('data-oms-subtitle-active'), false);
});

test('visible CC fallback waits for stable text, invalidates on seek, prefers timed native cues', () => {
  const f = fixture([], '');
  f.player.cc = 'Hello';
  f.api.start('s1', videoId);
  let state = f.poll();
  assert.equal(state.status, 'live');
  assert.equal(state.text, 'Hello');
  assert.equal(state.batch.length, 0);
  f.clock.now = 350;
  state = f.poll();
  assert.equal(state.batch[0].id, state.cueId);
  assert.equal(f.api.apply('s1', state.trackKey, {[state.cueId]:'你好'}), true);
  assert.equal(f.poll().translation, '你好');
  f.video.currentTime = 7;
  f.video.dispatchEvent(new Event('seeking'));
  assert.equal(f.poll().text,'');
  f.player.cc = 'New';
  assert.equal(f.poll().translation, '');
  f.video.textTracks = [{kind:'captions', mode:'showing', language:'en', activeCues:[
    {startTime:0,endTime:3,text:'old'}, {startTime:7,endTime:9,text:'Timed'},
  ]}];
  state = f.poll();
  assert.equal(state.text, 'Timed');
  assert.equal(state.batch[0].text, 'Timed');
  f.video.currentTime = 9;
  f.player.cc = '';
  assert.equal(f.poll().status,'none');
  assert.equal(f.reads.length, 0);
});

test('rejects other origins, stale player metadata and unsupported caption endpoints', () => {
  const f = fixture([track('en', '', otherId)], 'invalid');
  f.location.href = 'https://youtube.com.invalid/watch?v=' + videoId;
  assert.equal(f.api.start('s1', videoId), false);
  f.location.href = watch(videoId);
  f.api.start('s1', videoId);
  assert.equal(f.poll().status,'none');
  f.setTracks(otherId,[track('en')]);
  assert.equal(f.poll().status,'none');
  f.setTracks(videoId,[{...track('en'),baseUrl:'https://other.example/api/timedtext'}]);
  assert.equal(f.poll().status,'none');
  assert.equal(f.reads.length,0);
  f.window.dispatchEvent(new Event('pagehide'));
  assert.equal(f.poll().status,'ended');
});

test('empty and malformed track payloads fall back without looping the fetch', async () => {
  for (const payload of ['', '{invalid']) {
    const f = fixture([track('de')], payload);
    f.api.start('s1', videoId);
    await tick();
    assert.equal(f.poll().status,'none');
    assert.equal(f.poll().status,'none');
    assert.equal(f.reads.length,1);
  }
});

test('mobile player fallbacks keep native fullscreen in sync with no duplicate webpage overlay', async () => {
  for (const selector of ['ytm-player', '#player-container-id']) {
    const f = fixture([track('en')], json3([[0,2000,'One'], [2000,2000,'Two']]));
    const placeholder = {querySelector:() => null};
    f.document.getElementById = () => placeholder;
    f.document.querySelectorAll = name => name === selector ? [placeholder, f.player] : [];
    f.api.start('s1', videoId);
    await tick();
    assert.equal(f.overlay().children[1].textContent,'One');
    const state = f.api.poll('s1', true);
    assert.equal(state.text,'One');
    assert.equal(f.overlay(),undefined);
    f.video.currentTime = 2.1;
    f.video.dispatchEvent(new Event('timeupdate'));
    f.api.apply('s1', state.trackKey, {c1:'二'});
    assert.equal(f.overlay(),undefined);
    assert.equal(f.api.poll('s1', true).translation,'二');
    assert.equal(f.poll().translation,'二');
    assert.equal(f.overlay().children[2].textContent,'二');
  }
});
