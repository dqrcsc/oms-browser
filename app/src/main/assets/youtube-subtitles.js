/*
 * Caption parsing and original track selection adapted from qingjian-translator.
 * MIT License
 * Copyright (c) 2026 QingJian Contributors
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
(function () {
  'use strict';
  if (window.__omsYoutubeSubtitles) return;
  let active = null;
  const videoEvents = ['timeupdate', 'seeking', 'seeked', 'ratechange', 'pause'];
  const clean = value => String(value || '').replace(/\s+/g, ' ').trim();

  function watchId() {
    const url = new URL(location.href);
    return url.protocol === 'https:' && /^(www\.|m\.)?youtube\.com$/.test(url.hostname) &&
      url.pathname === '/watch' ? url.searchParams.get('v') : null;
  }

  function parsePayload(payload) {
    if (!payload || payload.length > 8 * 1024 * 1024) return [];
    const cues = [];
    function add(start, duration, text) {
      if (!Number.isFinite(start) || start < 0 || !text) return;
      cues.push({start, end: start + (Number.isFinite(duration) && duration > 0 ? duration : 2500), text});
    }
    if (payload.trimStart().startsWith('{')) {
      for (const event of JSON.parse(payload).events || []) {
        if (event?.tStartMs == null || !Array.isArray(event.segs)) continue;
        add(Number(event.tStartMs), Number(event.dDurationMs), clean(event.segs.map(seg => seg?.utf8 || '').join('')));
      }
    } else {
      const xml = new DOMParser().parseFromString(payload, 'text/xml');
      if (xml.querySelector('parsererror')) return [];
      for (const node of xml.querySelectorAll('text[start], p[t]')) {
        const srv3 = node.localName === 'p';
        const scale = srv3 ? 1 : 1000;
        add(Number(node.getAttribute(srv3 ? 't' : 'start')) * scale,
          Number(node.getAttribute(srv3 ? 'd' : 'dur')) * scale, clean(node.textContent));
      }
    }
    cues.sort((a, b) => a.start - b.start);
    const timeline = [];
    for (const cue of cues) {
      const prev = timeline[timeline.length - 1];
      if (prev?.start === cue.start) {
        if (prev.text !== cue.text) prev.text += ' ' + cue.text;
        prev.end = Math.max(prev.end, cue.end);
      } else {
        if (prev) prev.end = Math.min(prev.end, cue.start);
        timeline.push({...cue, id: 'c' + timeline.length});
      }
    }
    return timeline;
  }

  // Index of the last cue starting at or before t. The caller separately checks its exclusive end.
  function indexAt(cues, t) {
    let lo = 0, hi = cues.length;
    while (lo < hi) {
      const mid = Math.floor((lo + hi) / 2);
      if (cues[mid].start <= t) lo = mid + 1;
      else hi = mid;
    }
    return lo - 1;
  }

  function selectedTrack(player, response) {
    const tracks = response?.captions?.playerCaptionsTracklistRenderer?.captionTracks;
    if (!Array.isArray(tracks) || !tracks.length) return null;
    let selected;
    try { selected = player.getOption?.('captions', 'track'); } catch (_) {}
    const asr = track => track.kind === 'asr' || track.vssId?.startsWith('a.');
    const original = tracks.find(asr)?.languageCode?.split('-')[0];
    return tracks.find(t => selected?.vssId && t.vssId === selected.vssId) ||
      tracks.find(t => selected?.languageCode && t.languageCode === selected.languageCode && !!asr(t) === !!asr(selected)) ||
      tracks.find(t => /original|原声/i.test(t.name?.simpleText || t.name?.runs?.[0]?.text || '')) ||
      tracks.find(t => !asr(t) && t.languageCode?.split('-')[0] === original) ||
      tracks.find(asr) || tracks[0];
  }

  function trackUrl(track, videoId) {
    if (!track?.baseUrl) return '';
    try {
      const url = new URL(track.baseUrl, location.href);
      if (url.protocol !== 'https:' || !/(^|\.)youtube\.com$/.test(url.hostname) ||
          url.pathname !== '/api/timedtext' || url.username || url.password ||
          (url.searchParams.has('v') && url.searchParams.get('v') !== videoId)) return '';
      if (!url.searchParams.has('fmt')) url.searchParams.set('fmt', 'json3');
      return url.href;
    } catch (_) { return ''; }
  }

  function discover(s) {
    let response;
    try { response = s.player.getPlayerResponse?.(); } catch (_) {}
    if (response?.videoDetails?.videoId !== s.videoId) response = window.ytInitialPlayerResponse;
    if (response?.videoDetails?.videoId !== s.videoId) response = null;
    const track = selectedTrack(s.player, response);
    const url = trackUrl(track, s.videoId);
    const key = url ? JSON.stringify([track.vssId, track.kind, track.languageCode, url]) : '';
    if (key === s.descriptor) return;
    s.descriptor = key;
    s.cues = [];
    s.loading = !!url;
    // A -> B -> A is a new generation even if the URL returns to its original value.
    const generation = ++s.generation;
    s.source = null;
    s.key = '';
    s.lang = '';
    s.liveCue = null;
    s.translations.clear();
    if (!url) return;
    s.trackLanguage = String(track.languageCode || '');
    const read = window.__omsVideoCache?.readYoutubeTrack;
    const task = read ? read(s.videoId, url) : fetch(url, {credentials:'same-origin'}).then(r => {
      if (!r.ok) throw new Error('Caption track unavailable');
      return r.text();
    });
    Promise.resolve(task).then(payload => {
      if (active === s && generation === s.generation && watchId() === s.videoId) s.cues = parsePayload(payload);
    }).catch(() => {}).finally(() => {
      if (active !== s || generation !== s.generation) return;
      s.loading = false;
      refresh(s);
    });
  }

  const playerStyle = '[data-oms-subtitle-active] .ytp-caption-window-container{opacity:0!important}' +
    '[data-oms-subtitle-active] video::cue{color:transparent;background-color:transparent}';

  function removeOverlay(s) {
    if (s.overlay) {
      s.overlay.remove();
      s.overlay = null;
    }
    s.player?.removeAttribute('data-oms-subtitle-active');
  }

  function paint(s, state) {
    if (!state.text || !s.player || s.nativeFullscreen) { removeOverlay(s); return; }
    if (!s.overlay || s.overlay.parentNode !== s.player) {
      removeOverlay(s);
      s.overlay = document.createElement('div');
      s.overlay.id = 'oms-youtube-subtitles';
      s.overlay.style.cssText = 'position:absolute;left:3%;right:3%;bottom:14%;text-align:center;' +
        'z-index:25;pointer-events:none;user-select:none;color:white;font:600 clamp(13px,3.6vw,24px)/1.3 sans-serif;';
      const style = document.createElement('style');
      style.textContent = playerStyle;
      s.overlay.appendChild(style);
      for (const name of ['source', 'translation']) {
        const row = document.createElement('div');
        row.className = 'oms-subtitle-' + name;
        row.style.cssText = 'width:fit-content;max-width:100%;margin:1px auto;padding:0 .28em;' +
          'border-radius:3px;background:rgba(0,0,0,.76);overflow-wrap:anywhere;';
        s.overlay.appendChild(row);
        s[name + 'Row'] = row;
      }
      s.player.appendChild(s.overlay);
    }
    s.player.setAttribute('data-oms-subtitle-active', '');
    if (s.sourceRow.textContent !== state.text) s.sourceRow.textContent = state.text;
    if (s.translationRow.textContent !== state.translation) s.translationRow.textContent = state.translation;
    s.translationRow.hidden = !state.translation;
  }

  function visibleCC(player) {
    const segments = player.querySelectorAll('.ytp-caption-window-container .ytp-caption-segment');
    return clean(Array.from(segments).filter(el => el.getClientRects().length && getComputedStyle(el).visibility !== 'hidden')
      .map(el => el.textContent).join(' '));
  }

  function nativeLine(video, now) {
    for (const track of Array.from(video.textTracks || [])) {
      if (track.mode === 'disabled' || !['captions', 'subtitles'].includes(track.kind)) continue;
      let cues;
      try { cues = Array.from(track.activeCues || []); } catch (_) { continue; }
      const current = cues.filter(cue => cue.startTime <= now && now < cue.endTime);
      if (current.length) {
        const text = clean(current.map(cue => cue.text).join(' '));
        if (text) return { text, lang: track.language || '', key: 'native:' + (track.id || track.label || '') +
          ':' + (track.language || ''), stamp: String(current[0].startTime) };
      }
    }
    return null;
  }

  function source(s, name, lang) {
    if (s.source !== name || s.lang !== lang) {
      s.source = name;
      s.lang = lang;
      s.key = 't' + (++s.serial);
      s.translations = new Map();
      s.liveCue = null;
    }
  }

  function empty(status, id = '') {
    return {status, videoId:id, trackKey:'', languageCode:'', cueId:'', text:'', translation:'', batch:[]};
  }

  function snapshot(s) {
    const state = empty('none', s.videoId);
    if (!s.player || !s.video || s.player.classList.contains('ad-showing')) return {...state,status:'waiting'};
    const now = s.video.currentTime;
    if (!Number.isFinite(now)) return {...state,status:'waiting'};
    let cue, candidates = [];
    if (s.cues.length) {
      source(s, 'track', s.trackLanguage);
      state.status = 'track';
      const ms = now * 1000;
      const i = indexAt(s.cues, ms);
      if (i >= 0 && ms < s.cues[i].end) cue = s.cues[i];
      const start = cue ? i : i + 1;
      const size = cue && !s.translations.has(cue.id) ? 3 : 10;
      candidates = s.cues.slice(start, start + 10).filter(c => c.start <= ms + 30000 && !s.translations.has(c.id)).slice(0, size);
    } else {
      let live = nativeLine(s.video, now);
      if (!live) {
        const text = visibleCC(s.player);
        if (text !== s.blockedCC) s.blockedCC = null;
        if (text && text !== s.blockedCC) live = {text, key:'dom', lang:s.descriptor ? s.trackLanguage : '', stamp:''};
      }
      if (live) {
        source(s, live.key, live.lang);
        if (live.text !== s.liveCue?.text || live.stamp !== s.liveCue?.stamp) {
          s.liveCue = { id:'l' + (++s.liveSerial), text:live.text, stamp:live.stamp, seenAt:performance.now() };
          s.translations.clear();
        }
        cue = s.liveCue;
        // Rolling auto captions can append several words between ticks. Paint immediately,
        // but wait briefly for a stable line before sending its text to the model.
        const stable = live.key !== 'dom' || performance.now() - cue.seenAt >= 300;
        candidates = stable && !s.translations.has(cue.id) ? [cue] : [];
        state.status = 'live';
      } else {
        s.liveCue = null;
        state.status = s.loading ? 'waiting' : 'none';
      }
    }
    state.seekSerial = s.seekSerial;
    state.trackKey = s.key;
    state.languageCode = s.lang;
    if (cue) {
      state.cueId = cue.id;
      state.text = cue.text;
      state.translation = s.translations.get(cue.id) || '';
    }
    if (!s.video.seeking && !/^zh(?:-|$)/i.test(s.lang)) state.batch = candidates.map(({id,text}) => ({id,text}));
    return state;
  }

  function unbind(s) {
    for (const event of videoEvents) s.video?.removeEventListener(event, s.onClock);
    removeOverlay(s);
  }

  function end(s) {
    unbind(s);
    window.removeEventListener('yt-navigate-start', s.onNavigate);
    window.removeEventListener('pagehide', s.onNavigate);
    active = null;
  }

  function refresh(s) {
    if (s !== active) return empty('ended');
    if (watchId() !== s.videoId) { end(s); return empty('ended'); }
    let player = document.getElementById('movie_player');
    if (!player?.querySelector('video')) {
      player = null;
      for (const selector of ['.html5-video-player', 'ytm-player', '#player-container-id']) {
        player = Array.from(document.querySelectorAll(selector)).find(el => el.querySelector('video'));
        if (player) break;
      }
    }
    let playerId;
    try { playerId = player?.getVideoData?.()?.video_id; } catch (_) {}
    if (playerId && playerId !== s.videoId) { removeOverlay(s); return empty('waiting', s.videoId); }
    const video = player?.querySelector('video');
    if (s.player !== player || s.video !== video) {
      unbind(s);
      s.player = player;
      s.video = video;
      for (const event of videoEvents) video?.addEventListener(event, s.onClock);
    }
    if (player && video) discover(s);
    const state = snapshot(s);
    paint(s, state);
    return state;
  }

  window.__omsYoutubeSubtitles = {
    start(id, videoId) {
      if (!id || !videoId || window.top !== window || watchId() !== videoId) return false;
      if (active?.id === id && active.videoId === videoId) return true;
      if (active) end(active);
      const s = {id, videoId, descriptor:null, generation:0, serial:0, liveSerial:0, seekSerial:0, cues:[],
        translations:new Map(), key:'', lang:'', blockedCC:null};
      active = s;
      s.onClock = event => {
        if (event.type === 'seeking' && s.player) {
          s.seekSerial++;
          s.blockedCC = visibleCC(s.player);
          s.liveCue = null;
        }
        refresh(s);
      };
      s.onNavigate = () => { if (active === s) end(s); };
      window.addEventListener('yt-navigate-start', s.onNavigate);
      window.addEventListener('pagehide', s.onNavigate);
      refresh(s);
      return true;
    },
    poll(id, nativeFullscreen = false) {
      if (!active || active.id !== id) return empty('ended');
      active.nativeFullscreen = nativeFullscreen === true;
      return refresh(active);
    },
    apply(id, key, entries) {
      const s = active;
      if (!s || s.id !== id || !key || !entries || typeof entries !== 'object') return false;
      const state = refresh(s);
      if (s !== active || state.trackKey !== key) return false;
      for (const [cueId, value] of Object.entries(entries)) {
        if (typeof value !== 'string' || !value.trim()) continue;
        const index = /^c(\d+)$/.exec(cueId);
        if (s.liveCue?.id === cueId || (s.source === 'track' && index && s.cues[Number(index[1])]?.id === cueId)) {
          s.translations.set(cueId, value.trim());
        }
      }
      paint(s, snapshot(s));
      return true;
    },
    stop(id) {
      if (!active || active.id !== id) return false;
      end(active);
      return true;
    }
  };
})();
