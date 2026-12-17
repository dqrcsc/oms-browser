package com.oms.browser.page

/**
 * Self-contained JavaScript modules injected via AndroidX `WebViewCompat.addDocumentStartJavaScript`
 * and `evaluateJavascript` to power:
 * 1. WebRTC STUN/TURN UDP leak protection (P1-5);
 * 2. Reversible cosmetic ad/modal/scroll-lock removal + `显示本页隐藏元素` escape hatch (P2-3, P2-5);
 * 3. Pre-tagged block anchors (`data-oms-block-id`), SPA Readiness Gate, `L-Read` & `L-Interact` extraction;
 * 4. Debounced selection watcher (`200ms`) + `CSS.highlights` non-destructive cross-inline-tag highlighter (P3-1, P3-2).
 */
object BrowserDocumentScripts {

    // Use the same bounded, read-only selection both for the toolbar and just before a request.
    val selectionTextScript = """
        (function() {
          var el = document.activeElement;
          var sel = window.getSelection();
          if (!sel || sel.isCollapsed || (el && (el.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(el.tagName)))) return '';
          return sel.toString().replace(/\s+/g, ' ').trim().slice(0, 2000);
        })()
    """.trimIndent()

    /**
     * Checks whether a background page is safe to release under memory or idle trimming:
     * allows normal pages that contain search inputs, static forms, embeds or charts, while
     * protecting unsaved form/textarea/contenteditable drafts and active media playback.
     */
    val tabSleepSafetyProbeScript = """
        (function() {
          if (document.readyState !== 'complete' || document.designMode === 'on') return false;
          if (window.__omsEditableDirty) return false;
          var active = document.activeElement;
          if (active && active.isContentEditable) return false;
          var fields = document.querySelectorAll('input, textarea, select');
          for (var i = 0; i < fields.length; i++) {
            var el = fields[i];
            var tag = (el.tagName || '').toUpperCase();
            if (tag === 'TEXTAREA') {
              if (el.value !== el.defaultValue || (el.value || '').trim().length > 0) return false;
            } else if (tag === 'SELECT') {
              var opts = el.options || [];
              for (var j = 0; j < opts.length; j++) {
                if (opts[j].selected !== opts[j].defaultSelected) return false;
              }
            } else if (tag === 'INPUT') {
              var type = (el.type || 'text').toLowerCase();
              if (type === 'hidden' || type === 'submit' || type === 'button' || type === 'reset' || type === 'image') continue;
              if (type === 'checkbox' || type === 'radio') {
                if (el.checked !== el.defaultChecked) return false;
              } else if (type === 'file') {
                if (el.files && el.files.length > 0) return false;
              } else if (type === 'password') {
                if ((el.value || '').length > 0) return false;
              } else if (el.value !== el.defaultValue) {
                return false;
              }
            }
          }
          var media = document.querySelectorAll('video, audio');
          for (var m = 0; m < media.length; m++) {
            if (!media[m].paused || media[m].currentTime > 0) return false;
          }
          return true;
        })()
    """.trimIndent()

    fun buildSelectionWatcherScript(): String = """
        (function() {
          if (window.__omsSelectionInstalled) return;
          window.__omsSelectionInstalled = true;
          var selTimer = null;
          document.addEventListener('selectionchange', function() {
            if (selTimer) clearTimeout(selTimer);
            selTimer = setTimeout(function() {
              try {
                var sel = window.getSelection();
                var text = $selectionTextScript;
                if (window.omsBridge && typeof window.omsBridge.postMessage === 'function') {
                  var anchorBlock = '';
                  if (sel && sel.anchorNode) {
                    var cur = sel.anchorNode.nodeType === 1 ? sel.anchorNode : sel.anchorNode.parentElement;
                    while (cur && cur !== document.body) {
                      if (cur.getAttribute && cur.getAttribute('data-oms-block-id')) {
                        anchorBlock = cur.getAttribute('data-oms-block-id');
                        break;
                      }
                      cur = cur.parentElement;
                    }
                  }
                  window.omsBridge.postMessage(JSON.stringify({
                    type: 'selection_changed',
                    text: text,
                    blockAnchor: anchorBlock
                  }));
                }
              } catch (_) {}
            }, 200);
          });
        })();
    """.trimIndent()

    /**
     * Injected at `DOCUMENT_START` before any page script executes.
     */
    fun buildDocumentStartBootstrapScript(
        blockWebRtcUdp: Boolean = true,
        enableCosmeticClean: Boolean = true
    ): String = """
        (function() {
          if (window.__omsBootstrapInstalled) return;
          window.__omsBootstrapInstalled = true;
          window.__omsSnapshotRevision = 1;
          window.__omsCosmeticEnabled = ${if (enableCosmeticClean) "true" else "false"};

          // 1. P1-5: Freeze WebRTC PeerConnection to prevent UDP STUN/TURN bypassing proxy
          if (${if (blockWebRtcUdp) "true" else "false"}) {
            var blockedRtc = function() {
              throw new DOMException('WebRTC disabled by OmsBrowser proxy protection policy', 'NotAllowedError');
            };
            ['RTCPeerConnection', 'webkitRTCPeerConnection', 'mozRTCPeerConnection'].forEach(function(k) {
              try {
                if (k in window) {
                  Object.defineProperty(window, k, {
                    value: blockedRtc,
                    writable: false,
                    configurable: false
                  });
                }
              } catch (_) {}
            });
          }

          // 2. P2-3 & P2-5: Reversible Cosmetic Cleaner + Domain-Specific App-Banner & Fold Unlocker
          //    Never physically deletes DOM nodes so React/Vue hydration & VDOM diff never crash,
          //    and 100% reversible via `window.__omsRestoreHiddenElements()`.
          var GENERIC_COSMETIC_SELECTORS = [
            '[id^="div-gpt-ad"]',
            'ins.adsbygoogle',
            '[class*="ad-banner-floating"]',
            '[class*="open-in-app-banner"]',
            '[data-ad-slot]',
            '[id^="taboola-"]',
            '[class*="outbrain-"]'
          ];

          var SITE_COSMETIC_RULES = {
            'zhihu.com': [
              '.OpenInAppButton',
              '.MobileAppHeader-downloadLink',
              '.AppBanner',
              '.ModalWrap-item .ModalExp-content'
            ],
            'csdn.net': [
              '.feed-Sign-weixin',
              '.btn_open_app_prompt_div',
              '.wap-shadowbox',
              '#operate-open-app'
            ],
            'baidu.com': [
              '.afd-ad',
              '[class*="open-app-bar"]',
              '.layer-item-box'
            ],
            'bilibili.com': [
              '.m-navbar-openapp',
              '.open-app-bar',
              '.m-video-part-openapp',
              '.launch-app-btn.m-float-openapp'
            ],
            'xiaohongshu.com': [
              '.bottom-bar-container .open-app',
              '.launch-app-container'
            ],
            'jianshu.com': [
              '.call-app-btn',
              '#header-download-btn',
              '.download-app-guidance'
            ],
            'weibo.cn': [
              '.m-tips-tp',
              '.open-app-box'
            ]
          };

          function hideElementReversibly(el, maxSafeTextLen) {
            if (!el || el.getAttribute('data-oms-hidden') === '1') return;
            var textLen = (el.innerText || '').trim().length;
            if (textLen <= (maxSafeTextLen || 160)) {
              el.setAttribute('data-oms-hidden', '1');
            }
          }

          function applyCosmeticClean() {
            if (!window.__omsCosmeticEnabled || !document.documentElement) return;
            if (!document.getElementById('__oms_cosmetic_style')) {
              var st = document.createElement('style');
              st.id = '__oms_cosmetic_style';
              st.textContent = '[data-oms-hidden="1"] { display: none !important; visibility: hidden !important; pointer-events: none !important; }' +
                ' [data-oms-unfolded="1"] { max-height: none !important; height: auto !important; overflow: visible !important; }';
              (document.head || document.documentElement).appendChild(st);
            }
            for (var i = 0; i < GENERIC_COSMETIC_SELECTORS.length; i++) {
              var nodes = document.querySelectorAll(GENERIC_COSMETIC_SELECTORS[i]);
              for (var j = 0; j < nodes.length; j++) hideElementReversibly(nodes[j], 160);
            }
            var host = (location.hostname || '').toLowerCase();
            for (var domain in SITE_COSMETIC_RULES) {
              if (host === domain || host.endsWith('.' + domain)) {
                var sels = SITE_COSMETIC_RULES[domain];
                for (var s = 0; s < sels.length; s++) {
                  var matched = document.querySelectorAll(sels[s]);
                  for (var m = 0; m < matched.length; m++) hideElementReversibly(matched[m], 200);
                }
              }
            }
            // Safe reversible mobile article height-clamp unfold (e.g. CSDN / Jianshu mobile preview clamp)
            if (host.endsWith('csdn.net')) {
              var csdnBody = document.getElementById('article_content');
              if (csdnBody && csdnBody.style && csdnBody.style.height) {
                csdnBody.setAttribute('data-oms-orig-height', csdnBody.style.height);
                csdnBody.setAttribute('data-oms-unfolded', '1');
              }
              var hideBox = document.querySelector('.hide-article-box');
              if (hideBox) hideElementReversibly(hideBox, 120);
            }
          }

          window.__omsRestoreHiddenElements = function() {
            window.__omsCosmeticEnabled = false;
            var st = document.getElementById('__oms_cosmetic_style');
            if (st && st.parentNode) st.parentNode.removeChild(st);
            var hidden = document.querySelectorAll('[data-oms-hidden="1"]');
            for (var i = 0; i < hidden.length; i++) {
              hidden[i].removeAttribute('data-oms-hidden');
            }
            var unfolded = document.querySelectorAll('[data-oms-unfolded="1"]');
            for (var u = 0; u < unfolded.length; u++) {
              var origH = unfolded[u].getAttribute('data-oms-orig-height');
              if (origH) unfolded[u].style.height = origH;
              unfolded[u].removeAttribute('data-oms-unfolded');
            }
            if (document.body && getComputedStyle(document.body).overflow === 'hidden') {
              document.body.style.overflow = 'auto';
            }
            if (document.documentElement && getComputedStyle(document.documentElement).overflow === 'hidden') {
              document.documentElement.style.overflow = 'auto';
            }
            return hidden.length + unfolded.length;
          };

          // 3. Track DOM mutations for snapshotRevision & SPA readiness, plus rich-text draft edits
          window.__omsEditableDirty = false;
          document.addEventListener('input', function(e) {
            try {
              var target = e && e.target;
              if (target && (target.isContentEditable || (target.closest && target.closest('[contenteditable="true"],[contenteditable=""]')))) {
                window.__omsEditableDirty = true;
              }
            } catch (_) {}
          }, true);
          window.__omsLastMutationMs = Date.now();
          document.addEventListener('DOMContentLoaded', function() {
            applyCosmeticClean();
            try {
              var cleanTimer = null;
              var mo = new MutationObserver(function(muts) {
                window.__omsSnapshotRevision++;
                window.__omsLastMutationMs = Date.now();
                if (window.__omsCosmeticEnabled && !cleanTimer) {
                  cleanTimer = setTimeout(function() {
                    cleanTimer = null;
                    applyCosmeticClean();
                  }, 150);
                }
              });
              mo.observe(document.documentElement, { childList: true, subtree: true });
            } catch (_) {}
          });

          ${buildSelectionWatcherScript()}

          // 5. Non-intrusive Video & YouTube SPA / Bilibili CC Caption Telemetry (`video_telemetry` -> `omsBridge`)
          window.__omsVideoCache = { key: '', transcript: '', lang: '', fetching: false, lastPostMs: 0 };
          // Playback and the shorter telemetry transcript can consume the same timed-text response.
          var captionPayload = null;
          window.__omsVideoCache.readYoutubeTrack = function(videoId, url) {
            if (captionPayload && captionPayload.videoId === videoId && captionPayload.url === url) {
              return captionPayload.promise;
            }
            var entry = { videoId: videoId, url: url };
            entry.promise = fetch(url, { credentials: 'same-origin' }).then(function(r) {
              if (!r.ok) throw new Error('Caption track unavailable');
              return r.text();
            }).then(function(txt) {
              if (!txt.trim()) throw new Error('Empty caption track');
              return txt;
            }).catch(function(err) {
              if (captionPayload === entry) captionPayload = null;
              throw err;
            });
            captionPayload = entry;
            return entry.promise;
          };

          function formatClock(sec) {
            var s = Math.max(0, Math.floor(sec || 0));
            var m = Math.floor(s / 60);
            var r = s % 60;
            return String(m).padStart(2, '0') + ':' + String(r).padStart(2, '0');
          }

          function extractYoutubeVideoId(rawUrl) {
            try {
              var u = new URL(rawUrl || location.href);
              var vParam = u.searchParams.get('v');
              if (vParam) return vParam;
              var mShorts = /\/shorts\/([A-Za-z0-9_-]{6,})/.exec(u.pathname);
              if (mShorts) return mShorts[1];
              if (u.hostname.indexOf('youtu.be') >= 0) {
                var seg = u.pathname.replace(/^\/+/, '').split('/')[0];
                if (seg) return seg;
              }
            } catch (_) {}
            return '';
          }

          function resetVideoCacheForKey(nextKey) {
            if (captionPayload && captionPayload.videoId !== extractYoutubeVideoId(nextKey)) captionPayload = null;
            window.__omsVideoCache.key = nextKey || '';
            window.__omsVideoCache.transcript = '';
            window.__omsVideoCache.lang = '';
            window.__omsVideoCache.fetching = false;
          }

          function chooseCaptionTrack(tracks) {
            if (!tracks || !tracks.length) return null;
            var chosen = tracks[0];
            for (var i = 0; i < tracks.length; i++) {
              var lc = (tracks[i].languageCode || '').toLowerCase();
              if (lc.indexOf('zh') === 0) { chosen = tracks[i]; break; }
              if (lc.indexOf('en') === 0) { chosen = tracks[i]; }
            }
            return chosen;
          }

          function parseCaptionTracksFromHtml(html) {
            try {
              var marker = '"captionTracks":';
              var idx = html.indexOf(marker);
              if (idx < 0) return null;
              var arrStart = html.indexOf('[', idx + marker.length);
              if (arrStart < 0) return null;
              var depth = 0, inStr = false, escaped = false, arrEnd = -1;
              for (var i = arrStart; i < html.length && i < arrStart + 120000; i++) {
                var ch = html.charAt(i);
                if (inStr) {
                  if (escaped) { escaped = false; }
                  else if (ch === '\\') { escaped = true; }
                  else if (ch === '"') { inStr = false; }
                } else {
                  if (ch === '"') { inStr = true; }
                  else if (ch === '[') { depth++; }
                  else if (ch === ']') {
                    depth--;
                    if (depth === 0) { arrEnd = i; break; }
                  }
                }
              }
              if (arrEnd < 0) return null;
              return JSON.parse(html.slice(arrStart, arrEnd + 1));
            } catch (_) {
              return null;
            }
          }

          function fetchYoutubeTrackPayload(chosen, expectedKey) {
            if (!chosen || !chosen.baseUrl) {
              window.__omsVideoCache.fetching = false;
              return;
            }
            window.__omsVideoCache.lang = chosen.languageCode || '';
            var url = new URL(chosen.baseUrl, location.href);
            if (!url.searchParams.has('fmt')) url.searchParams.set('fmt', 'json3');
            window.__omsVideoCache.readYoutubeTrack(extractYoutubeVideoId(expectedKey), url.href)
              .then(function(txt) {
                if (window.__omsVideoCache.key !== expectedKey) return;
                window.__omsVideoCache.fetching = false;
                var lines = [];
                if (txt.trim().indexOf('{') === 0) {
                  var j = JSON.parse(txt);
                  var evs = j.events || [];
                  for (var e = 0; e < evs.length && lines.length < 450; e++) {
                    var segs = evs[e].segs;
                    if (!segs) continue;
                    var line = '';
                    for (var s = 0; s < segs.length; s++) line += (segs[s].utf8 || '');
                    line = line.replace(/\s+/g, ' ').trim();
                    if (line) {
                      var ts = formatClock((evs[e].tStartMs || 0) / 1000);
                      lines.push('[' + ts + '] ' + line);
                    }
                  }
                } else {
                  var doc = new DOMParser().parseFromString(txt, 'text/xml');
                  var nodes = doc.getElementsByTagName('text');
                  for (var n = 0; n < nodes.length && lines.length < 450; n++) {
                    var start = parseFloat(nodes[n].getAttribute('start') || '0');
                    var t = (nodes[n].textContent || '').replace(/\s+/g, ' ').trim();
                    if (t) lines.push('[' + formatClock(start) + '] ' + t);
                  }
                }
                if (lines.length > 0 && window.__omsVideoCache.key === expectedKey) {
                  window.__omsVideoCache.transcript = lines.join('\n').slice(0, 32000);
                  emitVideoTelemetry(true);
                }
              })
              .catch(function() {
                if (window.__omsVideoCache.key === expectedKey) {
                  window.__omsVideoCache.fetching = false;
                }
              });
          }

          function tryFetchYoutubeCaptions(videoKey) {
            if (!videoKey) return;
            if (window.__omsVideoCache.key !== videoKey) {
              resetVideoCacheForKey(videoKey);
            } else if (window.__omsVideoCache.fetching || window.__omsVideoCache.transcript) {
              return;
            }
            try {
              var currentVid = extractYoutubeVideoId(videoKey);
              var pr = window.ytInitialPlayerResponse;
              var prVid = pr && pr.videoDetails && pr.videoDetails.videoId ? String(pr.videoDetails.videoId) : '';
              var prMatches = pr && (!currentVid || !prVid || prVid === currentVid);
              var tracks = prMatches && pr.captions && pr.captions.playerCaptionsTracklistRenderer &&
                pr.captions.playerCaptionsTracklistRenderer.captionTracks;

              window.__omsVideoCache.fetching = true;
              if (tracks && tracks.length) {
                fetchYoutubeTrackPayload(chooseCaptionTrack(tracks), videoKey);
                return;
              }

              // Stale ytInitialPlayerResponse on YouTube SPA navigation: fetch fresh page HTML for current video
              fetch(location.href, { credentials: 'same-origin' })
                .then(function(r) { return r.text(); })
                .then(function(html) {
                  if (window.__omsVideoCache.key !== videoKey) return;
                  var freshTracks = parseCaptionTracksFromHtml(html);
                  var chosen = chooseCaptionTrack(freshTracks);
                  if (chosen) {
                    fetchYoutubeTrackPayload(chosen, videoKey);
                  } else {
                    window.__omsVideoCache.fetching = false;
                  }
                })
                .catch(function() {
                  if (window.__omsVideoCache.key === videoKey) {
                    window.__omsVideoCache.fetching = false;
                  }
                });
            } catch (_) {
              window.__omsVideoCache.fetching = false;
            }
          }

          function collectBilibiliMetadata() {
            var res = { bvid: '', upName: '', title: '', partInfo: '', desc: '' };
            try {
              var bvMatch = /\/video\/(BV[0-9A-Za-z]+)/i.exec(location.pathname || '');
              if (bvMatch) res.bvid = bvMatch[1];
              var st = window.__INITIAL_STATE__;
              if (st) {
                var vd = st.videoData || (st.reduxAsyncConnect && st.reduxAsyncConnect.videoInfo) || null;
                if (vd) {
                  if (!res.bvid && vd.bvid) res.bvid = String(vd.bvid);
                  if (vd.owner && vd.owner.name) res.upName = String(vd.owner.name).trim();
                  if (vd.title) res.title = String(vd.title).trim();
                  if (vd.desc) res.desc = String(vd.desc).trim();
                  var pages = vd.pages;
                  if (Array.isArray(pages) && pages.length > 1) {
                    var pIdx = 1;
                    try {
                      var sp = new URLSearchParams(location.search || '');
                      pIdx = Math.max(1, parseInt(sp.get('p') || String(st.p || 1), 10) || 1);
                    } catch (_) {}
                    var part = pages[pIdx - 1] || pages[0];
                    if (part && part.part) {
                      res.partInfo = 'P' + pIdx + '/' + pages.length + ': ' + String(part.part).trim();
                    }
                  }
                }
                if (!res.upName && st.upData && st.upData.name) {
                  res.upName = String(st.upData.name).trim();
                }
              }
            } catch (_) {}
            return res;
          }

          function collectHtml5TextTrackCues(v) {
            try {
              if (!v || !v.textTracks || !v.textTracks.length) return '';
              for (var i = 0; i < v.textTracks.length; i++) {
                var tr = v.textTracks[i];
                if (!tr || !tr.cues || !tr.cues.length) continue;
                var lines = [];
                for (var c = 0; c < tr.cues.length && lines.length < 400; c++) {
                  var cue = tr.cues[c];
                  var txt = (cue.text || '').replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();
                  if (txt) lines.push('[' + formatClock(cue.startTime || 0) + '] ' + txt);
                }
                if (lines.length > 0) return lines.join('\n').slice(0, 32000);
              }
            } catch (_) {}
            return '';
          }

          window.__omsCollectVideoTelemetry = function() {
            var v = document.querySelector('video');
            var host = (location.hostname || '').toLowerCase();
            var isYoutube = host.indexOf('youtube.com') >= 0 || host.indexOf('youtu.be') >= 0;
            var isBilibili = host.indexOf('bilibili.com') >= 0;
            var isVideoSite = isYoutube || isBilibili;
            if (!v && !isVideoSite) return null;

            var dur = v && isFinite(v.duration) ? Math.floor(v.duration) : 0;
            var cur = v && isFinite(v.currentTime) ? Math.floor(v.currentTime) : 0;
            if (!isVideoSite && dur < 20 && cur < 5) return null;

            var videoKey = location.href;
            if (window.__omsVideoCache.key && window.__omsVideoCache.key !== videoKey) {
              resetVideoCacheForKey(videoKey);
            }

            if (isYoutube) {
              tryFetchYoutubeCaptions(videoKey);
            } else if (!window.__omsVideoCache.transcript && v) {
              var trackText = collectHtml5TextTrackCues(v);
              if (trackText) {
                window.__omsVideoCache.key = videoKey;
                window.__omsVideoCache.transcript = trackText;
              }
            }

            var bili = isBilibili ? collectBilibiliMetadata() : null;
            var chEl = document.querySelector(
              'ytd-channel-name a, .slim-owner-channel-name, .up-name, .up-detail-top .up-name, .bili-video-card__info--author, [itemprop="author"], meta[name="author"]'
            );
            var channel = (bili && bili.upName)
              || (chEl ? (chEl.content || chEl.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 80) : '');
            var descEl = document.querySelector(
              '#description-inline-expander, .slim-video-metadata-description, .basic-desc-info, .desc-info-text, meta[name="description"], meta[property="og:description"]'
            );
            var rawDesc = (bili && bili.desc)
              || (descEl ? (descEl.content || descEl.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 1200) : '');
            var descParts = [];
            if (bili && bili.bvid) descParts.push('BV号: ' + bili.bvid);
            if (bili && bili.partInfo) descParts.push('分P: ' + bili.partInfo);
            if (rawDesc) descParts.push(rawDesc);
            var desc = descParts.join('\n').slice(0, 1400);

            var baseTitle = (bili && bili.title)
              || (document.title || '').replace(/\s*[-_]\s*(YouTube|哔哩哔哩.*|bilibili.*)$/i, '').trim()
              || document.title;
            var finalTitle = (bili && bili.partInfo && baseTitle.indexOf(bili.partInfo) < 0)
              ? (baseTitle + ' (' + bili.partInfo + ')')
              : baseTitle;

            return {
              type: 'video_telemetry',
              url: location.href,
              title: finalTitle,
              channel: channel,
              bvid: (bili && bili.bvid) || '',
              partInfo: (bili && bili.partInfo) || '',
              durationSec: dur,
              watchedSec: cur,
              description: desc,
              captionLang: window.__omsVideoCache.lang || '',
              captionTranscript: window.__omsVideoCache.transcript || ''
            };
          };

          function emitVideoTelemetry(force) {
            try {
              var now = Date.now();
              if (!force && now - (window.__omsVideoCache.lastPostMs || 0) < 6000) return;
              if (!window.omsBridge || typeof window.omsBridge.postMessage !== 'function') return;
              var data = window.__omsCollectVideoTelemetry();
              if (!data) return;
              if (!force && data.watchedSec < 8 && !data.captionTranscript) return;
              window.__omsVideoCache.lastPostMs = now;
              window.omsBridge.postMessage(JSON.stringify(data));
            } catch (_) {}
          }

          function handleVideoSpaNavigation() {
            var nextKey = location.href;
            if (window.__omsVideoCache.key !== nextKey) {
              resetVideoCacheForKey(nextKey);
              var host = (location.hostname || '').toLowerCase();
              if (host.indexOf('youtube.com') >= 0 || host.indexOf('youtu.be') >= 0) {
                tryFetchYoutubeCaptions(nextKey);
              }
            }
          }

          window.addEventListener('yt-navigate-finish', handleVideoSpaNavigation, true);
          window.addEventListener('popstate', handleVideoSpaNavigation, true);
          window.addEventListener('hashchange', handleVideoSpaNavigation, true);

          document.addEventListener('timeupdate', function(ev) {
            if (ev && ev.target && ev.target.tagName === 'VIDEO') emitVideoTelemetry(false);
          }, true);
        })();
    """.trimIndent()

    // Both snapshot coordinates and live highlights use this logical grid. Its slots retain
    // DOM cell references so a span resolves to the original element, including on later rows.
    private val tableGridScript = """
        function cellText(cell) {
          if (!cell) return '';
          var src = cell;
          if (cell.querySelector && cell.querySelector('[data-oms-tr="1"]')) {
            var clone = cell.cloneNode(true);
            var trs = clone.querySelectorAll('[data-oms-tr="1"]');
            for (var t = 0; t < trs.length; t++) {
              if (trs[t].parentNode) trs[t].parentNode.removeChild(trs[t]);
            }
            src = clone;
          }
          return (src.innerText || src.textContent || '').replace(/\s+/g, ' ').trim();
        }
        function tableGrid(table) {
          var rows = [], paths = [], labels = [], ends = [], owners = [];
          var group = null, startedBody = false, rowLimited = false, columnLimited = false;
          for (var r = 0; r < table.rows.length; r++) {
            var tr = table.rows[r], cells = tr.cells;
            if (tr.parentElement !== group) { ends = []; owners = []; group = tr.parentElement; }
            var grid = [], col = 0;
            for (var i = 0; i < cells.length; i++) {
              while (ends[col] > r) col++;
              var cell = cells[i], stop = Math.min(col + cell.colSpan, 256);
              if (stop < col + cell.colSpan) columnLimited = true;
              while (col < stop) {
                owners[col] = cell;
                ends[col] = cell.rowSpan === 0 ? Infinity : r + cell.rowSpan;
                col++;
              }
              if (col >= 256 && i + 1 < cells.length) { columnLimited = true; break; }
            }
            for (var c = 0; c < ends.length; c++) grid[c] = ends[c] > r ? owners[c] : null;
            var head = group.tagName === 'THEAD' || (!table.tHead && !startedBody && grid.length &&
              grid.every(function(h) { return h && h.tagName === 'TH' && !/^row(group)?$/.test(h.scope); }));
            if (head) {
              grid.forEach(function(h, c) {
                var path = paths[c] || (paths[c] = []);
                if (h && path[path.length - 1] !== h) path.push(h);
              });
              continue;
            }
            startedBody = true;
            if (!grid.some(function(x) { return x && x.tagName === 'TD'; })) continue;
            if (rows.length === 120) { rowLimited = true; break; }
            var rowHeaders = [];
            grid.forEach(function(h, c) {
              if (h && h.tagName === 'TH' && !/^col(group)?$/.test(h.scope)) rowHeaders.push(c);
            });
            labels.push(rowHeaders.length ? rowHeaders : [0]);
            rows.push(grid);
          }
          return { rows: rows, labels: labels, rowLimited: rowLimited, columnLimited: columnLimited,
            headers: paths.map(function(path) { return path.map(cellText).filter(Boolean).join(' / '); }) };
        }
    """.trimIndent()

    /**
     * Pre-tags semantic blocks (`data-oms-block-id="b001"`) and extracts `L-Read` structured JSON
     * (blocks, wide tables, captions, links, login-wall heuristic) without mutating visible layout.
     */
    fun buildExtractLReadSnapshotScript(): String = """
        (function() {
          var root = document.querySelector('article, main, [role="main"], #js_content, .post-content, .article-content') || document.body;
          if (!root) return JSON.stringify({ error: 'NO_BODY' });

          function extractCleanText(node, preserveLines) {
            if (!node) return '';
            var src = node;
            if (node.querySelector && node.querySelector('[data-oms-tr="1"]')) {
              var clone = node.cloneNode(true);
              var trNodes = clone.querySelectorAll('[data-oms-tr="1"]');
              for (var t = 0; t < trNodes.length; t++) {
                if (trNodes[t].parentNode) trNodes[t].parentNode.removeChild(trNodes[t]);
              }
              src = clone;
            }
            var raw = (src.innerText || src.textContent || '');
            return preserveLines ? raw.trim() : raw.replace(/\s+/g, ' ').trim();
          }

          // Detect obvious login wall
          var pwInputs = document.querySelectorAll('input[type="password"]');
          var bodyText = extractCleanText(document.body, false);
          var isLoginWall = pwInputs.length > 0 && bodyText.length < 1200;

          $tableGridScript
          var blockEls = root.querySelectorAll('h1, h2, h3, h4, p, li, pre, blockquote, table, figcaption');
          var blocks = [];
          var tables = [];
          var seq = 0;
          var rowLimited = false, columnLimited = false;

          for (var i = 0; i < blockEls.length && blocks.length < 600; i++) {
            var el = blockEls[i];
            if (el.closest('[data-oms-hidden="1"], [data-oms-tr="1"], nav, footer, header, aside')) continue;
            var tag = el.tagName.toLowerCase();
            if (tag !== 'table' && el.closest('table')) continue;

            var rawText = extractCleanText(el, false);
            if (!rawText && tag !== 'table') continue;

            seq++;
            var anchor = el.getAttribute('data-oms-block-id');
            if (!anchor) {
              anchor = 'b' + String(seq).padStart(3, '0');
              el.setAttribute('data-oms-block-id', anchor);
            }

            if (tag === 'table') {
              var layout = tableGrid(el);
              rowLimited = rowLimited || layout.rowLimited;
              columnLimited = columnLimited || layout.columnLimited;
              var capEl = el.querySelector('caption');
              var cap = capEl ? extractCleanText(capEl, false) : '';
              tables.push({ anchorId: anchor, caption: cap, headers: layout.headers, rowHeaderColumns: layout.labels,
                rows: layout.rows.map(function(row) { return row.map(cellText); }) });
              blocks.push({ anchorId: anchor, tag: 'table', plainText: rawText, markdown: '[表格 ' + anchor + '] ' + cap + ' ' + rawText.slice(0, 240) });
            } else {
              var md = rawText;
              if (tag === 'h1') md = '# ' + rawText;
              else if (tag === 'h2') md = '## ' + rawText;
              else if (tag === 'h3' || tag === 'h4') md = '### ' + rawText;
              else if (tag === 'li') md = '- ' + rawText;
              else if (tag === 'blockquote') md = '> ' + rawText;
              else if (tag === 'pre') md = '```\n' + extractCleanText(el, true) + '\n```';
              blocks.push({ anchorId: anchor, tag: tag, plainText: rawText, markdown: md });
            }
          }

          if (blocks.length === 0 && bodyText.length > 0) {
            blocks.push({ anchorId: 'b001', tag: 'p', plainText: bodyText.slice(0, 8000), markdown: bodyText.slice(0, 8000) });
          }

          var links = [];
          var aTags = root.querySelectorAll('a[href]');
          for (var k = 0; k < aTags.length && links.length < 120; k++) {
            var a = aTags[k];
            if (a.closest('[data-oms-hidden="1"], [data-oms-tr="1"]')) continue;
            var href = a.href || '';
            var lt = extractCleanText(a, false);
            if (!href.startsWith('http') || !lt) continue;
            var blk = a.closest('[data-oms-block-id]');
            links.push({ text: lt.slice(0, 80), href: href, blockAnchor: blk ? blk.getAttribute('data-oms-block-id') : '' });
          }

          var canonicalEl = document.querySelector('link[rel="canonical"]');
          var authorEl = document.querySelector('[rel="author"], [itemprop="author"], meta[name="author"]');
          return JSON.stringify({
            url: (canonicalEl && canonicalEl.href) ? canonicalEl.href : location.href,
            rawUrl: location.href,
            title: document.title || location.hostname,
            author: authorEl ? (authorEl.content || authorEl.innerText || '').trim().slice(0, 80) : '',
            isLoginWall: isLoginWall,
            coverageNote: [rowLimited ? "ROW_LIMIT" : "", columnLimited ? "COLUMN_LIMIT" : "", i < blockEls.length ? "BLOCK_LIMIT" : "", k < aTags.length ? "LINK_LIMIT" : ""].filter(Boolean).join(", "),
            snapshotRevision: window.__omsSnapshotRevision || 1,
            blocks: blocks,
            tables: tables,
            links: links
          });
        })();
    """.trimIndent()

    /**
     * Collects eligible visible prose blocks (`h1..h4, p, li, blockquote, figcaption`) for
     * immersive bilingual translation, tagging missing `data-oms-block-id` anchors and
     * prioritizing blocks near/below the current viewport (`rect.bottom >= -200`).
     */
    fun buildCollectTranslatableBlocksScript(maxBlocks: Int = 60): String = """
        (function() {
          var root = document.querySelector('article, main, [role="main"], #js_content, .post-content, .article-content') || document.body;
          if (!root) return '[]';

          var maxSeq = window.__omsBlockSeq || 0;
          var tagged = document.querySelectorAll('[data-oms-block-id]');
          for (var e = 0; e < tagged.length; e++) {
            var existingId = tagged[e].getAttribute('data-oms-block-id') || '';
            var m = /^b(\d+)$/.exec(existingId);
            if (m) {
              var n = parseInt(m[1], 10);
              if (n > maxSeq) maxSeq = n;
            }
          }

          function cleanBlockText(el) {
            var src = el;
            if (el.querySelector && el.querySelector('[data-oms-tr="1"]')) {
              var clone = el.cloneNode(true);
              var trs = clone.querySelectorAll('[data-oms-tr="1"]');
              for (var t = 0; t < trs.length; t++) {
                if (trs[t].parentNode) trs[t].parentNode.removeChild(trs[t]);
              }
              src = clone;
            }
            return (src.innerText || src.textContent || '').replace(/\s+/g, ' ').trim();
          }

          var candidates = root.querySelectorAll('h1, h2, h3, h4, p, li, blockquote, figcaption');
          var nearOrBelow = [];
          var above = [];
          var seenAnchors = Object.create(null);

          for (var i = 0; i < candidates.length; i++) {
            var el = candidates[i];
            if (el.closest('pre, code, nav, header, footer, [data-oms-hidden="1"], [data-oms-tr="1"]')) continue;
            var tag = el.tagName.toLowerCase();
            if ((tag === 'li' || tag === 'blockquote') && el.querySelector('p')) continue;
            var style = window.getComputedStyle ? window.getComputedStyle(el) : null;
            if (style && (style.display === 'none' || style.visibility === 'hidden')) continue;
            var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 1, height: 1, bottom: 0 };
            if (rect.width < 10 || rect.height < 8) continue;

            var text = cleanBlockText(el);
            if (!text || text.length < 12) continue;

            var anchor = el.getAttribute('data-oms-block-id');
            if (!anchor) {
              maxSeq++;
              anchor = 'b' + String(maxSeq).padStart(3, '0');
              el.setAttribute('data-oms-block-id', anchor);
            }
            if (seenAnchors[anchor]) continue;
            seenAnchors[anchor] = true;

            var item = { anchorId: anchor, text: text.slice(0, 2000) };
            if (rect.bottom >= -200) {
              nearOrBelow.push(item);
            } else {
              above.push(item);
            }
          }

          window.__omsBlockSeq = maxSeq;
          var limit = ${maxBlocks.coerceIn(1, 200)};
          return JSON.stringify(nearOrBelow.concat(above).slice(0, limit));
        })();
    """.trimIndent()

    /**
     * Non-destructively injects or updates `<oms-tr data-oms-tr="1">` nodes inside matching
     * `[data-oms-block-id="..."]` elements without mutating original page text nodes.
     */
    fun buildApplyBlockTranslationsScript(entriesJson: String): String = """
        (function() {
          var entries = $entriesJson;
          if (!Array.isArray(entries) || entries.length === 0) return '0';

          if (!document.getElementById('__oms_tr_style')) {
            var st = document.createElement('style');
            st.id = '__oms_tr_style';
            st.textContent = 'oms-tr[data-oms-tr="1"] {' +
              ' display: block !important;' +
              ' margin-top: 4px !important;' +
              ' margin-bottom: 2px !important;' +
              ' padding: 2px 0 2px 9px !important;' +
              ' border-left: 2.5px solid #0F766E !important;' +
              ' color: inherit !important;' +
              ' opacity: 0.84 !important;' +
              ' font-size: 0.94em !important;' +
              ' font-weight: 400 !important;' +
              ' line-height: 1.6 !important;' +
              ' word-break: break-word !important;' +
              '}';
            (document.head || document.documentElement).appendChild(st);
          }

          var applied = 0;
          for (var i = 0; i < entries.length; i++) {
            var item = entries[i];
            if (!item || !item.anchorId || !item.text) continue;
            var safeId = String(item.anchorId).replace(/["\\]/g, '');
            var host = document.querySelector('[data-oms-block-id="' + safeId + '"]');
            if (!host) continue;

            var tr = null;
            for (var c = 0; c < host.children.length; c++) {
              var ch = host.children[c];
              if (ch.tagName && ch.tagName.toLowerCase() === 'oms-tr' && ch.getAttribute('data-oms-tr') === '1') {
                tr = ch;
                break;
              }
            }
            if (!tr) {
              tr = document.createElement('oms-tr');
              tr.setAttribute('data-oms-tr', '1');
              tr.setAttribute('translate', 'no');
              host.appendChild(tr);
            }
            tr.textContent = String(item.text);
            applied++;
          }
          return String(applied);
        })();
    """.trimIndent()

    /**
     * Cleanly removes all injected `<oms-tr data-oms-tr="1">` translation nodes and stylesheet.
     */
    fun buildClearBlockTranslationsScript(): String = """
        (function() {
          var nodes = document.querySelectorAll('oms-tr[data-oms-tr="1"]');
          for (var i = 0; i < nodes.length; i++) {
            if (nodes[i].parentNode) nodes[i].parentNode.removeChild(nodes[i]);
          }
          var st = document.getElementById('__oms_tr_style');
          if (st && st.parentNode) st.parentNode.removeChild(st);
          return String(nodes.length);
        })();
    """.trimIndent()

    /**
     * Always encodes [raw] as a JS string literal. Inputs such as L3 element labels come from page
     * DOM text, so a value that merely *looks* quoted must never be spliced into script verbatim.
     */
    internal fun ensureJsStringLiteral(raw: String): String {
        return buildString(raw.length + 2) {
            append('"')
            for (ch in raw) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '<' -> append("\\u003c")
                    '>' -> append("\\u003e")
                    '\u2028' -> append("\\u2028")
                    '\u2029' -> append("\\u2029")
                    else -> if (ch < ' ') append(String.format("\\u%04x", ch.code)) else append(ch)
                }
            }
            append('"')
        }
    }

    private val crossRootDomHelperJs = """
        function __omsFindByEid(root, targetEid) {
          if (!root || !targetEid) return null;
          var safe = String(targetEid).replace(/["\\]/g, '');
          try {
            if (root.querySelector) {
              var direct = root.querySelector('[data-oms-eid="' + safe + '"]');
              if (direct) return direct;
            }
          } catch (_) {}
          var all = [];
          try {
            all = root.querySelectorAll ? root.querySelectorAll('*') : [];
          } catch (_) { all = []; }
          for (var i = 0; i < all.length; i++) {
            var node = all[i];
            if (node.shadowRoot) {
              var inShadow = __omsFindByEid(node.shadowRoot, targetEid);
              if (inShadow) return inShadow;
            }
            if (node.tagName && node.tagName.toLowerCase() === 'iframe') {
              try {
                var doc = node.contentDocument;
                if (doc) {
                  var inFrame = __omsFindByEid(doc, targetEid);
                  if (inFrame) return inFrame;
                }
              } catch (_) {}
            }
          }
          return null;
        }
    """.trimIndent()

    /**
     * Extracts `L-Interact` semantic controls (`@e1..@e80`) bound to `snapshotRevision` for L2/L3,
     * traversing document + open `shadowRoot` + same-origin `iframe.contentDocument` while skipping
     * hidden elements (`[data-oms-hidden="1"]`) and injected translation overlays (`[data-oms-tr="1"]`).
     */
    fun buildExtractLInteractObservationScript(): String = """
        (function() {
          var rev = window.__omsSnapshotRevision || 1;
          var selector = 'a[href], button, input, textarea, select, [role="button"], [role="tab"], [role="link"], [role="menuitem"], [role="checkbox"], [role="radio"]';
          var out = [];
          var seq = 0;
          var hasWall = false;
          var visitedRoots = [];

          function isSkipped(el) {
            try {
              if (!el || !el.tagName) return true;
              if (el.getAttribute && (el.getAttribute('data-oms-hidden') === '1' || el.getAttribute('data-oms-tr') === '1')) return true;
              if (el.closest && el.closest('[data-oms-hidden="1"], [data-oms-tr="1"]')) return true;
              var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
              var style = win && win.getComputedStyle ? win.getComputedStyle(el) : null;
              if (style && (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0')) return true;
            } catch (_) {}
            return false;
          }

          function detectWallInRoot(root) {
            if (!root || !root.querySelector) return;
            try {
              if (root.querySelector('input[type="password"]')) hasWall = true;
              if (root.querySelector('iframe[src*="recaptcha"], iframe[src*="hcaptcha"], iframe[src*="turnstile"], iframe[src*="captcha"], .g-recaptcha, .h-captcha, .cf-turnstile, [data-sitekey]')) {
                hasWall = true;
              }
            } catch (_) {}
          }

          function collectFromRoot(root, depth) {
            if (!root || depth > 5 || visitedRoots.indexOf(root) >= 0) return;
            visitedRoots.push(root);
            detectWallInRoot(root);

            var candidates = [];
            try {
              candidates = root.querySelectorAll ? root.querySelectorAll(selector) : [];
            } catch (_) { candidates = []; }

            for (var i = 0; i < candidates.length && out.length < 80; i++) {
              var el = candidates[i];
              if (isSkipped(el)) continue;
              var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : { width: 0, height: 0, top: 0, bottom: 0 };
              if (rect.width < 6 || rect.height < 6) continue;
              var tag = el.tagName.toLowerCase();
              var role = el.getAttribute('role') || tag;
              var label = (el.innerText || el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('title') || el.name || '').replace(/\s+/g, ' ').trim().slice(0, 80);
              if (!label && tag !== 'input' && tag !== 'textarea' && tag !== 'select') continue;
              seq++;
              var eid = '@e' + seq;
              try { el.setAttribute('data-oms-eid', eid); } catch (_) {}
              var inVp = rect.bottom >= 0 && rect.top <= (window.innerHeight || 844);
              var val = (tag === 'input' && el.type === 'password') ? '<REDACTED_PASSWORD>' : String(el.value || '').slice(0, 80);
              out.push({
                elementId: eid,
                tag: tag,
                role: role,
                label: label,
                href: el.href || '',
                currentValue: val,
                inViewport: inVp
              });
            }

            if (out.length >= 80 && hasWall) return;
            var allNodes = [];
            try {
              allNodes = root.querySelectorAll ? root.querySelectorAll('*') : [];
            } catch (_) { allNodes = []; }
            for (var j = 0; j < allNodes.length; j++) {
              var n = allNodes[j];
              if (n.getAttribute && (n.getAttribute('data-oms-hidden') === '1' || n.getAttribute('data-oms-tr') === '1')) continue;
              if (n.shadowRoot) {
                collectFromRoot(n.shadowRoot, depth + 1);
              }
              if (n.tagName && n.tagName.toLowerCase() === 'iframe') {
                var src = String(n.getAttribute('src') || '').toLowerCase();
                if (src.indexOf('recaptcha') >= 0 || src.indexOf('hcaptcha') >= 0 || src.indexOf('turnstile') >= 0) {
                  hasWall = true;
                }
                try {
                  var doc = n.contentDocument;
                  if (doc) collectFromRoot(doc, depth + 1);
                } catch (_) {}
              }
            }
          }

          collectFromRoot(document, 0);
          return JSON.stringify({
            pageUrl: location.href,
            title: document.title || '',
            snapshotRevision: rev,
            isLoginOrCaptchaWall: hasWall,
            nodes: out
          });
        })();
    """.trimIndent()

    private val confirmationMatchesJs = """
        function __omsMatchesConfirmation(el, guard) {
          if (!el || !el.isConnected || !guard || location.href !== guard.url ||
              (window.__omsSnapshotRevision || 1) !== guard.revision) return false;
          var tag = el.tagName.toLowerCase();
          var role = el.getAttribute('role') || tag;
          var label = (el.innerText || el.getAttribute('aria-label') || el.getAttribute('placeholder') ||
            el.getAttribute('title') || el.name || '').replace(/\s+/g, ' ').trim().slice(0, 80);
          var value = (tag === 'input' && el.type === 'password') ?
            '<REDACTED_PASSWORD>' : String(el.value || '').slice(0, 80);
          return tag === guard.tag && role === guard.role && label === guard.label &&
            (el.href || '') === guard.href && value === guard.value;
        }
    """.trimIndent()

    /**
     * Executes a validated L2/L3 DOM action (`CLICK`, React/Vue-safe `FILL`, `SELECT`, `SCROLL`)
     * locating `[data-oms-eid]` across document, open Shadow DOM, and same-origin iframes.
     */
    fun buildExecutePageActionScript(actionJson: String): String = """
        (function() {
          var cmd = $actionJson;
          if (!cmd || typeof cmd !== 'object') {
            return JSON.stringify({ ok: false, status: 'INVALID_COMMAND', currentUrl: location.href, snapshotRevision: window.__omsSnapshotRevision || 1 });
          }
          $crossRootDomHelperJs
          $confirmationMatchesJs
          if (cmd.confirmation) {
            var stamp = window.__omsPendingConfirmation;
            var current = __omsFindByEid(document, String(cmd.elementId || ''));
            if (!stamp || stamp.id !== cmd.confirmation.id || stamp.element !== current ||
                !__omsMatchesConfirmation(current, cmd.confirmation)) {
              return JSON.stringify({ ok: false, status: 'STALE_CONFIRMATION' });
            }
            window.__omsPendingConfirmation = null;
          }
          var actionType = String(cmd.actionType || '').toUpperCase();
          var eid = String(cmd.elementId || '');
          var inputValue = cmd.inputValue !== undefined && cmd.inputValue !== null ? String(cmd.inputValue) : '';

          if (actionType === 'SCROLL') {
            var lowerVal = inputValue.trim().toLowerCase();
            if (lowerVal === 'top') {
              window.scrollTo({ top: 0, behavior: 'smooth' });
            } else if (lowerVal === 'bottom') {
              window.scrollTo({ top: (document.documentElement.scrollHeight || document.body.scrollHeight || 2000), behavior: 'smooth' });
            } else {
              var dy = 520;
              if (lowerVal === 'up') dy = -520;
              else if (lowerVal === 'down') dy = 520;
              else if (lowerVal !== '' && !isNaN(Number(lowerVal))) dy = Number(lowerVal);
              window.scrollBy({ top: dy, behavior: 'smooth' });
            }
            window.__omsSnapshotRevision = (window.__omsSnapshotRevision || 1) + 1;
            window.__omsLastMutationMs = Date.now();
            return JSON.stringify({ ok: true, status: 'EXECUTED', currentUrl: location.href, snapshotRevision: window.__omsSnapshotRevision });
          }

          var el = __omsFindByEid(document, eid);
          if (!el) {
            return JSON.stringify({ ok: false, status: 'ELEMENT_NOT_FOUND', currentUrl: location.href, snapshotRevision: window.__omsSnapshotRevision || 1 });
          }

          if (el.scrollIntoView) {
            try { el.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'nearest' }); } catch (_) { el.scrollIntoView(); }
          }

          var tag = el.tagName ? el.tagName.toLowerCase() : '';
          if (actionType === 'CLICK') {
            try {
              if (typeof PointerEvent === 'function') {
                el.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true, cancelable: true, pointerType: 'touch' }));
              }
            } catch (_) {}
            try { el.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true })); } catch (_) {}
            try { el.dispatchEvent(new MouseEvent('mouseup', { bubbles: true, cancelable: true })); } catch (_) {}
            try { if (typeof el.focus === 'function') el.focus(); } catch (_) {}
            try { el.click(); } catch (_) {
              el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
            }
          } else if (actionType === 'FILL') {
            try { if (typeof el.focus === 'function') el.focus(); } catch (_) {}
            var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
            var proto = tag === 'textarea'
              ? (win.HTMLTextAreaElement && win.HTMLTextAreaElement.prototype)
              : (win.HTMLInputElement && win.HTMLInputElement.prototype);
            var nativeSetter = proto ? Object.getOwnPropertyDescriptor(proto, 'value') : null;
            if (nativeSetter && typeof nativeSetter.set === 'function' && (tag === 'input' || tag === 'textarea')) {
              nativeSetter.set.call(el, inputValue);
            } else if (el.isContentEditable) {
              el.textContent = inputValue;
            } else {
              el.value = inputValue;
            }
            el.dispatchEvent(new Event('input', { bubbles: true, cancelable: true }));
            el.dispatchEvent(new Event('change', { bubbles: true, cancelable: true }));
          } else if (actionType === 'SELECT') {
            if (tag !== 'select') {
              return JSON.stringify({ ok: false, status: 'NOT_A_SELECT', currentUrl: location.href, snapshotRevision: window.__omsSnapshotRevision || 1 });
            }
            var matched = null;
            var targetLower = inputValue.trim().toLowerCase();
            var opts = el.options || [];
            for (var k = 0; k < opts.length; k++) {
              var opt = opts[k];
              var txt = (opt.textContent || opt.text || '').trim();
              if (opt.value === inputValue || txt === inputValue) { matched = opt; break; }
            }
            if (!matched) {
              for (var m = 0; m < opts.length; m++) {
                var o2 = opts[m];
                var t2 = (o2.textContent || o2.text || '').trim().toLowerCase();
                if (String(o2.value || '').toLowerCase() === targetLower || t2 === targetLower || t2.indexOf(targetLower) >= 0) {
                  matched = o2; break;
                }
              }
            }
            if (!matched) {
              return JSON.stringify({ ok: false, status: 'OPTION_NOT_FOUND', currentUrl: location.href, snapshotRevision: window.__omsSnapshotRevision || 1 });
            }
            el.value = matched.value;
            matched.selected = true;
            el.dispatchEvent(new Event('input', { bubbles: true, cancelable: true }));
            el.dispatchEvent(new Event('change', { bubbles: true, cancelable: true }));
          } else {
            return JSON.stringify({ ok: false, status: 'UNSUPPORTED_ACTION', currentUrl: location.href, snapshotRevision: window.__omsSnapshotRevision || 1 });
          }

          window.__omsSnapshotRevision = (window.__omsSnapshotRevision || 1) + 1;
          window.__omsLastMutationMs = Date.now();
          return JSON.stringify({
            ok: true,
            status: 'EXECUTED',
            currentUrl: location.href,
            snapshotRevision: window.__omsSnapshotRevision
          });
        })();
    """.trimIndent()

    /**
     * Highlights an L3 sensitive target element (`[data-oms-l3-target="1"]`) with a SuJian amber
     * ring and scrolls it into view for human inspection — NEVER clicks or submits the element!
     */
    fun buildHighlightL3PrefillScript(escapedEid: String, escapedLabel: String, confirmationJson: String? = null): String {
        val eidLiteral = ensureJsStringLiteral(escapedEid)
        val labelLiteral = ensureJsStringLiteral(escapedLabel)
        return """
            (function() {
              $crossRootDomHelperJs
              $confirmationMatchesJs
              var guard = ${confirmationJson ?: "null"};
              var targetEid = $eidLiteral;
              var targetLabel = $labelLiteral;
              var prev = document.querySelectorAll('[data-oms-l3-target="1"]');
              for (var i = 0; i < prev.length; i++) {
                prev[i].removeAttribute('data-oms-l3-target');
                prev[i].removeAttribute('data-oms-l3-label');
              }
              var el = __omsFindByEid(document, targetEid);
              if (!el) {
                return JSON.stringify({ ok: false, status: 'ELEMENT_NOT_FOUND', elementId: targetEid });
              }
              if (guard && !__omsMatchesConfirmation(el, guard)) {
                return JSON.stringify({ ok: false, status: 'STALE_CONFIRMATION' });
              }
              window.__omsPendingConfirmation = guard ? { id: guard.id, element: el } : null;
              // A DOM insertion here would advance the very revision being confirmed.
              if (window.__omsL3Highlight) window.__omsL3Highlight.cancel();
              if (el.animate) {
                window.__omsL3Highlight = el.animate([
                  { outline: '3px solid #D97706', outlineOffset: '2px' },
                  { outline: '3px solid #D97706', outlineOffset: '2px' }
                ], { duration: 1000, iterations: Infinity });
              }
              el.setAttribute('data-oms-l3-target', '1');
              el.setAttribute('data-oms-l3-label', targetLabel);
              if (el.scrollIntoView) {
                try { el.scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'nearest' }); } catch (_) { el.scrollIntoView(); }
              }
              return JSON.stringify({ ok: true, status: 'HIGHLIGHTED', elementId: targetEid, label: targetLabel });
            })();
        """.trimIndent()
    }

    /**
     * Cross-inline-tag (`<code>`, `<a>`, `<strong>`) non-destructive highlighter using `TreeWalker(SHOW_TEXT)`
     * and modern `CSS.highlights` API so React/Vue virtual DOMs are NEVER mutated!
     */
    fun buildHighlightQuoteScript(escapedExact: String, escapedBlockAnchor: String, escapedUrl: String = "null"): String = """
        (function() {
          if ($escapedUrl !== null && location.href !== $escapedUrl) return JSON.stringify({ status: 'STALE' });
          var targetExact = $escapedExact.replace(/\s+/g, ' ').trim();
          var hintAnchor = $escapedBlockAnchor;
          if (!targetExact) return JSON.stringify({ status: 'NOT_FOUND' });

          function findRangeInContainer(container) {
            var walker = document.createTreeWalker(container, NodeFilter.SHOW_TEXT, null);
            var segs = [];
            var normChars = [];
            var lastSpace = true;
            var node;
            while ((node = walker.nextNode())) {
              var raw = node.nodeValue || '';
              for (var i = 0; i < raw.length; i++) {
                var ch = raw[i];
                var isWs = /\s/.test(ch) || ch === '\u00a0';
                if (isWs) {
                  if (!lastSpace) {
                    segs.push({ node: node, offset: i });
                    normChars.push(' ');
                    lastSpace = true;
                  }
                } else {
                  segs.push({ node: node, offset: i });
                  normChars.push(ch);
                  lastSpace = false;
                }
              }
            }
            var flat = normChars.join('').trimEnd();
            var firstIdx = flat.indexOf(targetExact);
            if (firstIdx < 0) return { count: 0, range: null };
            var secondIdx = flat.indexOf(targetExact, firstIdx + 1);
            if (secondIdx >= 0) return { count: 2, range: null };

            var startMap = segs[firstIdx];
            var endMap = segs[firstIdx + targetExact.length - 1];
            var range = document.createRange();
            range.setStart(startMap.node, startMap.offset);
            range.setEnd(endMap.node, endMap.offset + 1);
            return { count: 1, range: range };
          }

          var res = null;
          if (hintAnchor) {
            var hinted = document.querySelector('[data-oms-block-id="' + hintAnchor + '"]');
            if (hinted) res = findRangeInContainer(hinted);
          }
          if (!res || res.count === 0) {
            res = findRangeInContainer(document.body);
          }
          if (!res || res.count === 0) return JSON.stringify({ status: 'NOT_FOUND' });
          if (res.count > 1) return JSON.stringify({ status: 'AMBIGUOUS' });

          var r = res.range;
          var startEl = r.startContainer.parentElement;
          if (startEl && startEl.scrollIntoView) {
            startEl.scrollIntoView({ behavior: 'smooth', block: 'center' });
          }

          if (window.CSS && CSS.highlights) {
            if (!document.getElementById('__oms_hl_style')) {
              var st = document.createElement('style');
              st.id = '__oms_hl_style';
              st.textContent = '::highlight(oms-source-quote) { background-color: rgba(250, 204, 21, 0.48); color: inherit; }';
              (document.head || document.documentElement).appendChild(st);
            }
            CSS.highlights.set('oms-source-quote', new Highlight(r));
          } else {
            var sel = window.getSelection(); sel.removeAllRanges(); sel.addRange(r);
          }
          return JSON.stringify({ status: 'LOCATED_UNIQUE' });
        })();
    """.trimIndent()

    /** Locate a cell only when the document, row label, column header and value still match. */
    fun buildHighlightTableCellScript(quotedArgs: String): String = """
        (function(a) {
          if (location.href !== a.url) return 'STALE';
          var tables = Array.from(document.querySelectorAll('table[data-oms-block-id]'))
            .filter(function(t) { return t.getAttribute('data-oms-block-id') === a.anchor; });
          if (tables.length !== 1) return 'NOT_FOUND';
          var table = tables[0];
          // Earlier snapshots indexed physical cells. Their indices are ambiguous in a merged table.
          if (a.legacyGrid && ((table.tHead && table.tHead.rows.length > 1) ||
              table.querySelector('[rowspan]:not([rowspan="1"]),[colspan]:not([colspan="1"])'))) return 'STALE';
          $tableGridScript
          var layout = tableGrid(table), row = layout.rows[a.row], cell = row && row[a.column];
          var label = row && Array.from(new Set(layout.labels[a.row].map(function(c) { return cellText(row[c]); }))).join(' / ');
          if (!cell || cellText(cell) !== a.exact || label !== a.label ||
              (layout.headers[a.column] || '') !== a.header || cellText(table.caption) !== a.caption) return 'STALE';
          cell.scrollIntoView({block:'center',inline:'nearest'});
          if (window.CSS && CSS.highlights) {
            if (!document.getElementById('__oms_hl_style')) {
              var hlSt = document.createElement('style');
              hlSt.id = '__oms_hl_style';
              hlSt.textContent = '::highlight(oms-source-quote) { background-color: rgba(250, 204, 21, 0.48); color: inherit; }';
              (document.head || document.documentElement).appendChild(hlSt);
            }
            var range = document.createRange();
            range.selectNodeContents(cell);
            CSS.highlights.set('oms-source-quote', new Highlight(range));
          }
          if (!document.getElementById('__oms_cell_hl_style')) {
            var cellSt = document.createElement('style');
            cellSt.id = '__oms_cell_hl_style';
            cellSt.textContent = '[data-oms-cell-hl="1"] { outline: 2px solid #D97706 !important; outline-offset: -1px !important; background-color: rgba(250, 204, 21, 0.32) !important; transition: background-color 0.25s ease, outline-color 0.25s ease !important; }';
            (document.head || document.documentElement).appendChild(cellSt);
          }
          var prevCells = document.querySelectorAll('[data-oms-cell-hl="1"]');
          for (var p = 0; p < prevCells.length; p++) {
            prevCells[p].removeAttribute('data-oms-cell-hl');
          }
          cell.setAttribute('data-oms-cell-hl', '1');
          window.__omsLastHighlightedCellText = cellText(cell);
          if (window.__omsCellHlTimer) clearTimeout(window.__omsCellHlTimer);
          window.__omsCellHlTimer = setTimeout(function() {
            window.__omsCellHlTimer = null;
            if (cell && cell.getAttribute('data-oms-cell-hl') === '1') {
              cell.removeAttribute('data-oms-cell-hl');
            }
          }, 3500);
          return 'LOCATED_UNIQUE';
        })($quotedArgs)
    """.trimIndent()

    fun buildExtractVideoTelemetryScript(): String = """
        (function() {
          if (typeof window.__omsCollectVideoTelemetry === 'function') {
            var d = window.__omsCollectVideoTelemetry();
            return d ? JSON.stringify(d) : '';
          }
          return '';
        })();
    """.trimIndent()
}
