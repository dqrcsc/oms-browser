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

          // 3. Track DOM mutations for snapshotRevision & SPA readiness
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

          // 4. P3-1: 200ms debounced selection watcher -> WebMessageListener (`omsBridge`)
          var selTimer = null;
          document.addEventListener('selectionchange', function() {
            if (selTimer) clearTimeout(selTimer);
            selTimer = setTimeout(function() {
              try {
                var sel = window.getSelection();
                var text = sel ? sel.toString().replace(/\s+/g, ' ').trim() : '';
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
                    text: text.slice(0, 2000),
                    length: text.length,
                    blockAnchor: anchorBlock
                  }));
                }
              } catch (_) {}
            }, 200);
          });

          // 5. Non-intrusive Video & YouTube/Bilibili CC Caption Telemetry (`video_telemetry` -> `omsBridge`)
          window.__omsVideoCache = { key: '', transcript: '', lang: '', fetching: false, lastPostMs: 0 };

          function formatClock(sec) {
            var s = Math.max(0, Math.floor(sec || 0));
            var m = Math.floor(s / 60);
            var r = s % 60;
            return String(m).padStart(2, '0') + ':' + String(r).padStart(2, '0');
          }

          function tryFetchYoutubeCaptions(videoKey) {
            if (!videoKey || window.__omsVideoCache.key === videoKey || window.__omsVideoCache.fetching) return;
            try {
              var pr = window.ytInitialPlayerResponse;
              var tracks = pr && pr.captions && pr.captions.playerCaptionsTracklistRenderer &&
                pr.captions.playerCaptionsTracklistRenderer.captionTracks;
              if (!tracks || !tracks.length) return;
              var chosen = tracks[0];
              for (var i = 0; i < tracks.length; i++) {
                var lc = (tracks[i].languageCode || '').toLowerCase();
                if (lc.indexOf('zh') === 0) { chosen = tracks[i]; break; }
                if (lc.indexOf('en') === 0) { chosen = tracks[i]; }
              }
              if (!chosen || !chosen.baseUrl) return;
              window.__omsVideoCache.key = videoKey;
              window.__omsVideoCache.fetching = true;
              window.__omsVideoCache.lang = chosen.languageCode || '';
              var url = chosen.baseUrl.indexOf('fmt=') >= 0 ? chosen.baseUrl : (chosen.baseUrl + '&fmt=json3');
              fetch(url, { credentials: 'same-origin' })
                .then(function(r) { return r.text(); })
                .then(function(txt) {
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
                  if (lines.length > 0) {
                    window.__omsVideoCache.transcript = lines.join('\n').slice(0, 32000);
                    emitVideoTelemetry(true);
                  }
                })
                .catch(function() { window.__omsVideoCache.fetching = false; });
            } catch (_) {
              window.__omsVideoCache.fetching = false;
            }
          }

          window.__omsCollectVideoTelemetry = function() {
            var v = document.querySelector('video');
            var host = (location.hostname || '').toLowerCase();
            var isVideoSite = host.indexOf('youtube.com') >= 0 || host.indexOf('youtu.be') >= 0 || host.indexOf('bilibili.com') >= 0;
            if (!v && !isVideoSite) return null;

            var dur = v && isFinite(v.duration) ? Math.floor(v.duration) : 0;
            var cur = v && isFinite(v.currentTime) ? Math.floor(v.currentTime) : 0;
            if (!isVideoSite && dur < 20 && cur < 5) return null;

            if (host.indexOf('youtube.com') >= 0) {
              tryFetchYoutubeCaptions(location.href);
            }

            var chEl = document.querySelector(
              'ytd-channel-name a, .slim-owner-channel-name, .up-name, .bili-video-card__info--author, [itemprop="author"], meta[name="author"]'
            );
            var channel = chEl ? (chEl.content || chEl.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 80) : '';
            var descEl = document.querySelector(
              '#description-inline-expander, .slim-video-metadata-description, .basic-desc-info, meta[name="description"], meta[property="og:description"]'
            );
            var desc = descEl ? (descEl.content || descEl.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 1200) : '';
            return {
              type: 'video_telemetry',
              url: location.href,
              title: (document.title || '').replace(/\s*-\s*(YouTube|哔哩哔哩.*)$/i, '').trim() || document.title,
              channel: channel,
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

          document.addEventListener('timeupdate', function(ev) {
            if (ev && ev.target && ev.target.tagName === 'VIDEO') emitVideoTelemetry(false);
          }, true);
        })();
    """.trimIndent()

    // Both snapshot coordinates and live highlights use this logical grid. Its slots retain
    // DOM cell references so a span resolves to the original element, including on later rows.
    private val tableGridScript = """
        function cellText(cell) { return cell ? (cell.innerText || '').replace(/\s+/g, ' ').trim() : ''; }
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

          // Detect obvious login wall
          var pwInputs = document.querySelectorAll('input[type="password"]');
          var bodyText = (document.body.innerText || '').replace(/\s+/g, ' ').trim();
          var isLoginWall = pwInputs.length > 0 && bodyText.length < 1200;

          $tableGridScript
          var blockEls = root.querySelectorAll('h1, h2, h3, h4, p, li, pre, blockquote, table, figcaption');
          var blocks = [];
          var tables = [];
          var seq = 0;
          var rowLimited = false, columnLimited = false;

          for (var i = 0; i < blockEls.length && blocks.length < 600; i++) {
            var el = blockEls[i];
            if (el.closest('[data-oms-hidden="1"], nav, footer, header, aside')) continue;
            var tag = el.tagName.toLowerCase();
            if (tag !== 'table' && el.closest('table')) continue;

            var rawText = (el.innerText || '').replace(/\s+/g, ' ').trim();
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
              var cap = capEl ? (capEl.innerText || '').trim() : '';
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
              else if (tag === 'pre') md = '```\n' + (el.innerText || '').trim() + '\n```';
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
            var href = a.href || '';
            var lt = (a.innerText || '').replace(/\s+/g, ' ').trim();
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
     * Extracts `L-Interact` semantic controls (`@e1..@eN`) bound to `snapshotRevision` for L2/L3.
     */
    fun buildExtractLInteractObservationScript(): String = """
        (function() {
          var rev = window.__omsSnapshotRevision || 1;
          var candidates = document.querySelectorAll('a[href], button, input, textarea, select, [role="button"], [role="tab"]');
          var out = [];
          var seq = 0;
          for (var i = 0; i < candidates.length && out.length < 80; i++) {
            var el = candidates[i];
            if (el.closest('[data-oms-hidden="1"]')) continue;
            var rect = el.getBoundingClientRect();
            if (rect.width < 6 || rect.height < 6) continue;
            var tag = el.tagName.toLowerCase();
            var role = el.getAttribute('role') || tag;
            var label = (el.innerText || el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.name || '').replace(/\s+/g, ' ').trim().slice(0, 80);
            if (!label && tag !== 'input' && tag !== 'textarea' && tag !== 'select') continue;
            seq++;
            var eid = '@e' + seq;
            el.setAttribute('data-oms-eid', eid);
            var inVp = rect.bottom >= 0 && rect.top <= (window.innerHeight || 844);
            var val = (tag === 'input' && el.type === 'password') ? '<REDACTED_PASSWORD>' : (el.value || '').slice(0, 80);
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
          return JSON.stringify({
            pageUrl: location.href,
            title: document.title || '',
            snapshotRevision: rev,
            isLoginOrCaptchaWall: document.querySelectorAll('input[type="password"]').length > 0,
            nodes: out
          });
        })();
    """.trimIndent()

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
