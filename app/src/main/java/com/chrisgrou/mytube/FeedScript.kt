package com.chrisgrou.mytube

/**
 * JavaScript injected into m.youtube.com. It does two independent things:
 *
 * (Getting to Settings used to be attempted here too — three different ways of
 * injecting a "MyTube" row/bar into the page, all confirmed working against a
 * captured DOM snapshot, none of them rendering anything on the real device.
 * Given up on: MainActivity now has a plain native button instead, which
 * doesn't depend on YouTube's markup at all.)
 *
 * 1. Blocks ads, in the two ways request-level blocking (AdBlocker.kt) can't:
 *    strips the ad fields out of the /youtubei/v1/player response before
 *    YouTube's own code reads it (that's what removes pre-roll/mid-roll ads,
 *    whose media comes from the same hosts as real video), and hides sponsored
 *    items in the feed. The player patching depends on this script running at
 *    document-start, before any page script.
 *
 * 2. Forces a preferred playback quality (Settings), by calling the player's own
 *    `setPlaybackQuality`/`setPlaybackQualityRange` — the same IFrame Player API
 *    method YouTube's own embeds use, confirmed exposed on the mobile web player
 *    too (`#movie_player`, class `ytp-mweb-player`, in a real captured watch-page
 *    DOM). Applied once per video (on its `loadedmetadata`), so a manual change
 *    the user makes afterward for that video isn't fought.
 *
 * 3. Hides community "posts" that show images instead of a video — never touches
 *    normal video items (`ytm-rich-item-renderer`) or the Shorts shelf, since
 *    those use different element tags. Confirmed against a real captured DOM
 *    (m.youtube.com, Sept 2026): a community post is
 *    `ytm-rich-section-renderer > div.rich-section-content >
 *    ytm-backstage-post-thread-renderer > ytm-backstage-post-renderer`, so hiding
 *    the `ytm-rich-section-renderer` ancestor removes the whole card cleanly
 *    (header, text, images, like/comment row) with no leftover gap.
 *    Runs on a MutationObserver + interval because m.youtube.com is a
 *    single-page app that swaps content without a full page load.
 *
 * Because this is scraping a third-party page we don't control, the selectors
 * below are best-effort and may need updating if YouTube changes its markup.
 */
object FeedScript {

    /** In two parts, as Java allows a constant 64 KB; joined only when running, for the same reason. */
    val SCRIPT: String by lazy { listOf(FIRST_HALF, SECOND_HALF).joinToString("") }

    private const val FIRST_HALF = """
(function() {
  if (window.__mytubeInstalled) return;
  window.__mytubeInstalled = true;

  // Read once and kept: these are checked on every JSON.parse and every DOM
  // change, and asking native each time blocks the page. __mytubeApplyFilter
  // re-reads them when the user comes back from Settings.
  var hideEnabled = true;
  var adBlockEnabled = true;
  var fastStartEnabled = false;
  var homeLayout = 'cards';
  var hiddenElements = '';
  var threadedReplies = false;
  var pauseShortForComments = false;
  function readPreferences() {
    try { hideEnabled = window.MyTubeNative.isHideImagePostsEnabled(); } catch (e) {}
    try { adBlockEnabled = window.MyTubeNative.isAdBlockEnabled(); } catch (e) {}
    try { homeLayout = window.MyTubeNative.getHomeLayout(); } catch (e) {}
    try { hiddenElements = window.MyTubeNative.getHiddenElements(); } catch (e) {}
    try { fastStartEnabled = window.MyTubeNative.isFastStartEnabled(); } catch (e) {}
    try { threadedReplies = window.MyTubeNative.isThreadedRepliesEnabled(); } catch (e) {}
    try { pauseShortForComments = window.MyTubeNative.isPauseShortForCommentsEnabled(); } catch (e) {}
  }
  readPreferences();

  // ---------------------------------------------------------------------------
  // Background audio: never let the page find out it was backgrounded.
  //
  // One of three parts: PlaybackService.kt keeps the process alive and
  // WindowVisibilityGate.kt stops Chromium itself from pausing the video. This
  // one is for the page: YouTube's own player watches the Page
  // Visibility API and pauses the video the moment the tab is reported hidden,
  // the same way most video sites do to save battery. So document.hidden/
  // visibilityState are pinned to "visible", and the visibility/lifecycle events
  // are swallowed before any YouTube listener sees them — same trick already
  // proven for a similar problem in the no-algo-fb project.
  //
  // This works despite running after YouTube's own scripts start listening
  // because of *where* it intercepts: capture phase on window, which the DOM
  // walks before anything registered on document (where visibilitychange
  // actually dispatches, and where YouTube's own listener lives) ever sees the
  // event. Capture order beats registration order here.
  // ---------------------------------------------------------------------------
  function pinVisible(prop, value) {
    try {
      Object.defineProperty(document, prop, { configurable: true, get: function() { return value; } });
    } catch (e) {}
  }
  pinVisible('hidden', false);
  pinVisible('webkitHidden', false);
  pinVisible('visibilityState', 'visible');
  pinVisible('webkitVisibilityState', 'visible');

  var SUPPRESSED_LIFECYCLE_EVENTS = [
    'visibilitychange', 'webkitvisibilitychange', 'pagehide', 'pageshow', 'freeze', 'resume'
  ];

  function suppressLifecycleEvent(event) {
    event.stopImmediatePropagation();
    event.stopPropagation();
  }

  for (var li = 0; li < SUPPRESSED_LIFECYCLE_EVENTS.length; li++) {
    window.addEventListener(SUPPRESSED_LIFECYCLE_EVENTS[li], suppressLifecycleEvent, true);
  }

  // Also stop new listeners for those events from being registered at all —
  // covers window-targeted events a capturing window listener can't get ahead
  // of (it IS the window listener). Every other event type passes through.
  var nativeAddEventListener = EventTarget.prototype.addEventListener;
  EventTarget.prototype.addEventListener = function(type, listener, options) {
    if (listener !== suppressLifecycleEvent && SUPPRESSED_LIFECYCLE_EVENTS.indexOf(type) >= 0) {
      return;
    }
    return nativeAddEventListener.call(this, type, listener, options);
  };

  // ---------------------------------------------------------------------------
  // Videos that start with their sound.
  //
  // YouTube's player keeps a few <video> elements made during a click on its page, as
  // browsers let those play with sound. With none left it starts muted, showing "Tap to
  // unmute". Here a video is often chosen on another page (the one over the mini player,
  // another app), so there is no click on this one. This WebView plays sound without any,
  // so the player's own listener is called when it's added, before it loads a video, and
  // from then on to keep some ready.
  // ---------------------------------------------------------------------------
  var unlockVideos = null;
  function keepUnlocked() {
    if (unlockVideos) unlockVideos();
  }
  var origAddEventListener = window.addEventListener;
  window.addEventListener = function(type, listener) {
    origAddEventListener.apply(window, arguments);
    if ((type !== 'click' && type !== 'touchstart') || typeof listener !== 'function') return;
    try {
      // Minified, but these two are what it's for.
      var source = Function.prototype.toString.call(listener);
      if (source.length > 400 || !/["']VIDEO["']/i.test(source) || !/\.load\(\)/.test(source)) return;
      unlockVideos = listener;
      keepUnlocked();
    } catch (e) { unlockVideos = null; }
  };

  // ---------------------------------------------------------------------------
  // In-stream (pre-roll / mid-roll) ad removal.
  //
  // These ads can't be blocked by URL: their media comes from the same
  // googlevideo.com hosts as the real video, and the instructions to play them
  // ride inside the ordinary /youtubei/v1/player response. So instead we strip
  // the ad fields out of that response before YouTube's own code ever reads it.
  // This only works because the whole script is injected at document-start
  // (WebViewCompat.addDocumentStartJavaScript), i.e. before any page script runs.
  // ---------------------------------------------------------------------------
  var AD_KEYS = ['adPlacements', 'playerAds', 'adSlots', 'adBreakHeartbeatParams'];

  // videoId -> when its player response arrived and how many ads came with it;
  // only used by the [start] timing log below.
  var playerResponses = {};

  // videoId -> its chapters, for the column in fullscreen. They come with what's around the
  // video rather than with the video itself, and maybe before the page goes to it.
  var chapters = {};
  // videoId -> the address of its channel's picture, from the same place.
  var channelPictures = {};
  // videoId -> the id of its channel.
  var channelIds = {};
  function keepChapters(next) {
    if (!next || !next.playerOverlays) return;
    try {
      var id = next.currentVideoEndpoint.watchEndpoint.videoId;
      keepChannelPicture(id, next);
      var found = [];
      var bar = next.playerOverlays.playerOverlayRenderer.decoratedPlayerBarRenderer;
      var map = bar && bar.decoratedPlayerBarRenderer.playerBar.multiMarkersPlayerBarRenderer.markersMap || [];
      for (var i = 0; i < map.length && !found.length; i++) {
        found = (map[i].value.chapters || []).map(function(c) {
          var title = c.chapterRenderer.title;
          return [c.chapterRenderer.timeRangeStartMillis,
            title.simpleText || (title.runs || []).map(function(run) { return run.text; }).join('')];
        });
      }
      chapters[id] = JSON.stringify(found);
    } catch (e) {}
  }

  function keepChannelPicture(id, next) {
    try {
      var section = next.contents.singleColumnWatchNextResults.results.results.contents.filter(function(part) {
        return part.slimVideoMetadataSectionRenderer;
      })[0];
      // Wherever it is in there, which YouTube changes: the only pictures from this host
      // are of channels, and the first is of the video's.
      var json = JSON.stringify(section);
      var found = /"(?:https:)?(\/\/yt3\.(?:ggpht|googleusercontent)\.com\/[^"]+)"/.exec(json);
      var channel = /"browseId":"(UC[\w-]{22})"/.exec(json);
      if (channel && !channelIds[id]) channelIds[id] = channel[1];
      if (found) channelPictures[id] = 'https:' + found[1].replace(/=s\d+-/, '=s176-');
    } catch (e) {}
  }

  function handleResponse(obj) {
    if (!obj || typeof obj !== 'object') return obj;
    if (Array.isArray(obj)) {
      // get_watch answers with a list: [{ playerResponse: ... }, ...]
      for (var i = 0; i < obj.length && i < 10; i++) {
        if (obj[i] && obj[i].playerResponse) handleResponse(obj[i].playerResponse);
        if (obj[i]) keepChapters(obj[i].watchNextResponse || obj[i].response || obj[i]);
      }
      return obj;
    }
    if (obj.playabilityStatus) checkPlayability(obj);
    keepChapters(obj.watchNextResponse || obj.response || obj);
    // More certain than what's in the page around it, where others may be mentioned.
    if (obj.videoDetails && obj.videoDetails.channelId) channelIds[obj.videoDetails.videoId] = obj.videoDetails.channelId;
    if (obj.videoDetails && obj.streamingData) {
      playerResponses[obj.videoDetails.videoId] = {
        at: Date.now(),
        ads: (obj.adPlacements || []).length + (obj.adSlots || []).length
      };
      if (!onShortsPage()) {
        undoPreviewMode(obj);
      }
    }
    if (adBlockEnabled) {
      for (var k = 0; k < AD_KEYS.length; k++) {
        if (AD_KEYS[k] in obj) {
          try { delete obj[AD_KEYS[k]]; } catch (e) {}
        }
      }
    }
    if (obj.playerResponse) handleResponse(obj.playerResponse);
    if (obj.player_response) handleResponse(obj.player_response);
    return obj;
  }

  // Responses parsed in JS (XHR, inline JSON).
  var origParse = JSON.parse;
  JSON.parse = function() {
    return handleResponse(origParse.apply(this, arguments));
  };

  // Responses read via fetch().json() — that's native and never goes through
  // the JSON.parse above, so it needs its own patch.
  if (window.Response && Response.prototype && Response.prototype.json) {
    var origJson = Response.prototype.json;
    Response.prototype.json = function() {
      var url = this.url;
      return origJson.apply(this, arguments).then(handleResponse).then(function(response) { return addGifs(response, url); });
    };
    // How the page reads its comments: as text, parsed later.
    var origText = Response.prototype.text;
    Response.prototype.text = function() {
      var url = this.url;
      return origText.apply(this, arguments).then(function(text) {
        if (!continuations.length || text.indexOf('"commentImageAttachmentViewModel":{') < 0) return text;
        var response;
        try { response = origParse(text); } catch (e) { return text; }
        return Promise.resolve(addGifs(response, url)).then(function() { return origStringify(response); });
      });
    };
  }

  // GIFs in comments. The mobile site is told only that there is one ("GIFs are not
  // supported on this device"), though it can show it when it's given the address. The
  // desktop site is given it, so the same comments are asked for as that would, and the
  // address is filled in before the page reads its own answer. Asked for signed out:
  // comments are public. If that fails or takes long, the page's text stays.
  var GIFS_WAIT_MS = 3000;
  // The last requests for more of a list, newest first: an answer doesn't say which it's for.
  var continuations = [];

  function keepContinuation(body) {
    if (typeof body.continuation !== 'string' || !body.context || !body.context.client) return;
    if (continuations[0] && continuations[0].token === body.continuation) return;
    continuations.unshift({ token: body.continuation, client: body.context.client });
    continuations.length = Math.min(continuations.length, 4);
  }

  // Top or newest comments. The mobile site has no control for it, but the token that asks
  // for the comments says which, and the answer to one for their first page replaces the
  // list. So the other one is asked for where the page would ask for more of them.
  var SORT_TOKEN_MAX = 400;
  var SORT_TIMEOUT_MS = 6000;
  var sorts = {};
  var sortPending = null;

  function tokenBytes(token) {
    return atob(decodeURIComponent(token).replace(/-/g, '+').replace(/_/g, '/'));
  }

  function tokenText(bytes) {
    return encodeURIComponent(btoa(bytes).replace(/\+/g, '-').replace(/\//g, '_'));
  }

  // Of a token for comments: their video, where the order is in it (0 top, 1 newest), and
  // how to write it back with another. In those of Shorts it's a level deeper.
  function readSort(bytes) {
    var at = /\x22\x0b([\w-]{11})\x30[\x00\x01]/.exec(bytes);
    if (at) {
      var i = at.index + 14;
      return {
        video: at[1],
        newest: bytes.charCodeAt(i) === 1,
        section: bytes.indexOf('comments-section') >= 0,
        write: function(newest) { return bytes.slice(0, i) + String.fromCharCode(newest ? 1 : 0) + bytes.slice(i + 1); }
      };
    }
    var nested = /qgM[\w-]+(%3D)*/.exec(bytes);
    if (!nested) return null;
    var inner = readSort(tokenBytes(nested[0]));
    if (!inner) return null;
    return {
      video: inner.video,
      newest: inner.newest,
      section: inner.section,
      write: function(newest) {
        // Same length, so nothing around it changes.
        return bytes.replace(nested[0], tokenText(inner.write(newest)));
      }
    };
  }

  function sortedRequest(body) {
    var token = body.continuation;
    if (typeof token !== 'string' || !body.context) return body;
    if (token.length >= SORT_TOKEN_MAX) {
      // The request for more of them, which is long. Every time it's written down, as the
      // page may do that more than once for one request.
      if (sortPending && !sortPending.from) sortPending.from = token;
      if (!sortPending || token !== sortPending.from) return body;
      sortPending.sent = true;
      return Object.assign({}, body, { continuation: sortPending.token });
    }
    var sort = null;
    try { sort = readSort(tokenBytes(token)); } catch (e) {}
    // A first page of comments, which the page is about to show.
    if (sort && sort.section) sorts[sort.video] = { token: token, newest: sort.newest };
    return body;
  }

  var SORT_BOX = 'mytube-sort';

  function currentVideo() {
    var short = /^\/shorts\/([\w-]{11})/.exec(location.pathname);
    return short ? short[1] : videoIdIn(location.href);
  }

  // What asks for more comments, at the end of the list; not for the replies to one.
  function moreComments(panel) {
    var all = panel.querySelectorAll('ytm-continuation-item-renderer');
    for (var i = all.length - 1; i >= 0; i--) {
      if (!all[i].closest('ytm-comment-thread-renderer, ytm-comment-replies-renderer')) return all[i];
    }
    return null;
  }

  function firstComments(panel) {
    return Array.prototype.slice.call(panel.querySelectorAll('ytm-comment-thread-renderer'), 0, 4)
      .map(function(c) { return c.textContent.slice(0, 80); }).join('|');
  }

  function showOrder(newest) {
    var sort = sorts[currentVideo()];
    if (sortPending || !sort || sort.newest === newest) return;
    var header = document.querySelector('#' + SORT_BOX);
    var panel = header && header.closest('ytm-engagement-panel');
    var list = panel && panel.querySelector(COMMENTS_LIST);
    var more = panel && moreComments(panel);
    if (!list || !more) return;
    var token;
    try { token = tokenText(readSort(tokenBytes(sort.token)).write(newest)); } catch (e) { return; }
    var pending = sortPending = { panel: panel, token: token, sent: false };
    var before = firstComments(panel);
    var started = Date.now();
    sort.newest = newest;
    list.style.opacity = '0.3';
    var wait = setInterval(function() {
      var done = pending.sent && firstComments(panel) !== before;
      if (!done && Date.now() - started < SORT_TIMEOUT_MS && panel.isConnected) {
        var bar = moreComments(panel);
        if (!pending.sent && bar) bar.scrollIntoView({ block: 'end' });
        return;
      }
      clearInterval(wait);
      if (!done) {
        sort.newest = !newest;
        try { window.MyTubeNative.logDebug('MyTube[sort] nothing came, asked=' + pending.sent); } catch (e) {}
      }
      sortPending = null;
      list.scrollTop = 0;
      list.style.opacity = '';
      applySort();
    }, 100);
    more.scrollIntoView({ block: 'end' });
    applySort();
  }

  // In the header of the comments, so that it takes no room from them.
  function applySort() {
    var head = document.querySelector('ytm-comments-header-renderer');
    var panel = head && head.closest('ytm-engagement-panel');
    var header = panel && panel.querySelector('.engagement-panel-section-list-header');
    var box = document.getElementById(SORT_BOX);
    var sort = sorts[currentVideo()];
    // Without more comments to ask for, there is no way to ask, and little to put in order.
    var shown = header && sort && (sortPending || moreComments(panel));
    if (!shown) {
      if (box) box.remove();
      return;
    }
    if (!box || box.parentNode !== header) {
      if (box) box.remove();
      box = document.createElement('div');
      box.id = SORT_BOX;
      box.style.cssText = 'display:flex;flex:0 0 auto;align-self:center;margin:0 4px 0 auto;border-radius:16px;' +
        'background:rgba(128,128,128,0.18);padding:2px;font-size:12px;line-height:16px;font-weight:500;white-space:nowrap';
      ['\u039a\u03bf\u03c1\u03c5\u03c6\u03b1\u03af\u03b1', '\u039d\u03b5\u03cc\u03c4\u03b5\u03c1\u03b1'].forEach(function(label, i) {
        var option = document.createElement('div');
        option.setAttribute('role', 'button');
        option.textContent = label;
        option.style.cssText = 'padding:5px 9px;border-radius:14px';
        option.addEventListener('click', function(e) {
          e.stopPropagation();
          showOrder(i === 1);
        });
        box.appendChild(option);
      });
      header.insertBefore(box, header.querySelector('.close-button'));
    }
    for (var i = 0; i < box.children.length; i++) {
      var on = (i === 1) === sort.newest;
      var option = box.children[i];
      option.setAttribute('aria-pressed', String(on));
      setStyle(option, 'background', on ? 'rgba(128, 128, 128, 0.45)' : 'transparent');
      setStyle(option, 'opacity', on ? '1' : '0.7');
    }
  }

  function setStyle(element, name, value) {
    if (element.style[name] !== value) element.style[name] = value;
  }

  function findGifs(obj, found) {
    if (!obj || typeof obj !== 'object') return found;
    if (obj.commentImageAttachmentViewModel) found.push(obj.commentImageAttachmentViewModel);
    for (var key in obj) findGifs(obj[key], found);
    return found;
  }

  // The comments of Shorts are asked for by a name for the mobile site, inside the token,
  // and are without the addresses whoever asks. The desktop site has its own:
  // FEcomment_shorts_mweb_top_level -> FEcomment_shorts_web_top_level. The token is
  // <5 bytes> <length of the rest> 0x12 <length of the name> <name> ...
  function desktopToken(token) {
    try {
      var bytes = atob(decodeURIComponent(token).replace(/-/g, '+').replace(/_/g, '/'));
      var at = 5;
      while (bytes.charCodeAt(at) > 127) at++;
      var rest = bytes.slice(at + 1);
      var nameEnd = 2 + rest.charCodeAt(1);
      var name = rest.slice(2, nameEnd);
      if (rest.charCodeAt(0) !== 0x12 || !/^FEcomment_\w*mweb_/.test(name)) return token;
      name = name.replace('mweb_', 'web_');
      rest = rest[0] + String.fromCharCode(name.length) + name + rest.slice(nameEnd);
      var length = '';
      for (var left = rest.length; ; left >>= 7) {
        length += String.fromCharCode(left > 127 ? left & 127 | 128 : left);
        if (left <= 127) break;
      }
      return encodeURIComponent(btoa(bytes.slice(0, 5) + length + rest).replace(/\+/g, '-').replace(/\//g, '_'));
    } catch (e) { return token; }
  }

  function addGifs(response, url) {
    if (!continuations.length || !response || !(response.onResponseReceivedEndpoints || response.onResponseReceivedActions)) {
      return response;
    }
    var missing;
    try {
      missing = findGifs(response, []).filter(function(gif) { return !gif.image && gif.externalImageId; });
    } catch (e) { return response; }
    if (!missing.length) return response;
    var filled = fillGifs(missing, continuations.slice(), /\/v1\/browse/.test(url) ? 'browse' : 'next').catch(function() {});
    var late = new Promise(function(resolve) { setTimeout(resolve, GIFS_WAIT_MS); });
    return Promise.race([filled, late]).then(function() { return response; });
  }

  function fillGifs(missing, requests, endpoint) {
    var request = requests.shift();
    if (!request || !missing.length) return Promise.resolve();
    var client = Object.assign({}, request.client, { clientName: 'WEB' });
    return fetch('/youtubei/v1/' + endpoint + '?prettyPrint=false', {
      method: 'POST',
      credentials: 'omit',
      headers: { 'Content-Type': 'application/json' },
      body: origStringify({ context: { client: client }, continuation: desktopToken(request.token) })
    }).then(function(answer) {
      return answer.ok ? origJson.call(answer) : null;
    }).then(function(answer) {
      var gifs = {};
      findGifs(answer, []).forEach(function(gif) { if (gif.image) gifs[gif.externalImageId] = gif; });
      return fillGifs(missing.filter(function(gif) {
        var full = gifs[gif.externalImageId];
        if (!full) return true;
        ['image', 'width', 'height', 'aspectRatio', 'unavailableText'].forEach(function(key) { gif[key] = full[key]; });
        return false;
      }), requests, endpoint);
    });
  }

  // The very first player response is assigned as a plain object literal by an
  // inline script, so neither patch above sees it — intercept the assignment.
  try {
    var initialPlayerResponse;
    Object.defineProperty(window, 'ytInitialPlayerResponse', {
      configurable: true,
      get: function() { return initialPlayerResponse; },
      set: function(value) { initialPlayerResponse = handleResponse(value); }
    });
  } catch (e) {}

  // ---------------------------------------------------------------------------
  // Fast start, unless turned off in Settings: getting rid of the wait that
  // replaces a stripped pre-roll.
  //
  // Measured on the user's phone: with ads in the response, the media only starts
  // arriving after 4-10s, about as long as the ad would have lasted; without any,
  // in under 0.7s. So the ads must not be planned in the first place, which is
  // what uBlock Origin gets on www.youtube.com by changing the player request.
  // Of its three ways, this is the only one that got no ads for every video here
  // (clientScreen CHANNEL and params oAEBogYBLg got them anyway). The price is that
  // YouTube seems to take it for a preview: the sound was off and the controls
  // didn't appear. So whatever in the answer asks for that is removed.
  // ---------------------------------------------------------------------------
  var NO_ADS_PARAMS = 'eAFgAQ';
  var STUCK_AFTER_MS = 15000;

  // videoId -> how its last player request was sent, for the log.
  var requestVariants = {};
  var failedVideos = {};

  function copyWith(obj, key, value) {
    var copy = Object.assign({}, obj);
    copy[key] = value;
    return copy;
  }

  // Returns a changed copy if this is the body of a player request (on its own,
  // or as part of get_watch), otherwise the same object.
  function changePlayerRequest(body) {
    var client = body.context && body.context.client;
    if (!client || onShortsPage()) return body;
    var request = body.playbackContext ? body : body.playerRequest;
    if (!request || !request.playbackContext || !request.videoId) return body;

    if (failedVideos[request.videoId]) {
      requestVariants[request.videoId] = 'gave-up';
      return body;
    }
    requestVariants[request.videoId] = 'eafg' + (request.params ? '/had-params' : '');
    var changed = copyWith(request, 'params', NO_ADS_PARAMS);
    return request === body ? changed : copyWith(body, 'playerRequest', changed);
  }

  function undoPreviewMode(response) {
    var config = response.playerConfig;
    if (!config || !isRequestChanged(response.videoDetails.videoId)) return;
    delete config.inlinePlaybackConfig;
    if (config.audioConfig) delete config.audioConfig.muteOnStart;
  }

  function isRequestChanged(videoId) {
    return !!requestVariants[videoId] && requestVariants[videoId] !== 'gave-up';
  }

  var origStringify = JSON.stringify;
  JSON.stringify = function(value) {
    var args = arguments;
    if (value && value.continuation) {
      try { value = sortedRequest(value); args = [value].concat(Array.prototype.slice.call(arguments, 1)); } catch (e) {}
      keepContinuation(value);
    }
    if (fastStartEnabled && adBlockEnabled && value && typeof value === 'object') {
      try {
        args = Array.prototype.slice.call(arguments);
        args[0] = changePlayerRequest(value);
      } catch (e) { args = arguments; }
    }
    return origStringify.apply(this, args);
  };

  function watchedVideoId() {
    var match = location.pathname === '/watch' && /[?&]v=([\w-]{11})/.exec(location.search);
    return match ? match[1] : '';
  }

  // Loads the video again with an ordinary request.
  function giveUpVariant(videoId, reason) {
    if (!isRequestChanged(videoId) || failedVideos[videoId] || videoId !== watchedVideoId()) return;
    failedVideos[videoId] = true;
    try {
      window.MyTubeNative.logDebug('MyTube[try] ' + requestVariants[videoId] + ' failed: ' + reason);
      document.getElementById('movie_player').loadVideoById(videoId);
    } catch (e) {}
  }

  function checkPlayability(response) {
    var status = response.playabilityStatus.status;
    if (!fastStartEnabled || !status || status === 'OK') return;
    var videoId = (response.videoDetails && response.videoDetails.videoId) || watchedVideoId();
    // Later, so that the page has dealt with this answer first.
    setTimeout(function() { giveUpVariant(videoId, status); }, 500);
  }

  document.addEventListener('loadstart', function(e) {
    if (!fastStartEnabled) return;
    var video = e.target;
    var videoId = watchedVideoId();
    setTimeout(function() {
      if (video.isConnected && video.readyState === 0 && !video.paused) giveUpVariant(videoId, 'stuck');
    }, STUCK_AFTER_MS);
  }, true);

  // Last-resort fallback for an ad that still starts playing: burn through it.
  // Gated on YouTube's own ad-playing markers so a real video is never scrubbed.
  var AD_PLAYING_SELECTOR = '.ad-showing, .ytp-ad-player-overlay, .ytp-ad-module, .ytmAdBadge';
  var AD_SKIP_SELECTOR = '.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytmAdsSkipButton, ' +
    '[aria-label*="Skip ad"], [aria-label*="Παράλειψη"]';

  function skipVideoAd() {
    if (!adBlockEnabled) return;
    if (!document.querySelector(AD_PLAYING_SELECTOR)) return;

    var skip = document.querySelector(AD_SKIP_SELECTOR);
    if (skip) { skip.click(); return; }

    var video = document.querySelector('video');
    if (video && isFinite(video.duration) && video.duration > 0) {
      try { video.currentTime = video.duration; } catch (e) {}
    }
  }

  // ---------------------------------------------------------------------------
  // Display ads in the feed / search results. Ad renderers change names often, so
  // rather than relying only on tag names this also looks for YouTube's own
  // "Sponsored" badge inside a feed item and hides the whole item. Each item is
  // scanned once (data-mytube-adscan) to keep this cheap on a long feed.
  // ---------------------------------------------------------------------------
  var AD_TAG_SELECTOR = 'ytm-promoted-sparkles-web-renderer, ytm-promoted-video-renderer, ' +
    'ytm-promoted-sparkles-text-search-renderer, ytm-companion-slot-renderer, ' +
    'ytm-action-companion-ad-renderer, ytm-display-ad-renderer, ytm-carousel-ad-renderer, ' +
    'ytm-search-pyv-renderer, ad-slot-renderer, ytm-ad-slot-renderer, ytd-ad-slot-renderer';
  var AD_BADGES = ['sponsored', 'ad', 'ads', 'διαφήμιση', 'χορηγούμενο', 'χορηγειται'];
  var FEED_ITEM_SELECTOR = 'ytm-rich-item-renderer, ytm-rich-section-renderer, ytm-item-section-renderer, ytm-video-with-context-renderer';

  function hideElement(el) {
    el.style.setProperty('display', 'none', 'important');
    el.setAttribute('data-mytube-ad-hidden', '1');
  }

  function hideAds() {
    if (!adBlockEnabled) return;

    var byTag = document.querySelectorAll(AD_TAG_SELECTOR);
    for (var i = 0; i < byTag.length; i++) {
      hideElement(byTag[i].closest(FEED_ITEM_SELECTOR) || byTag[i]);
    }

    var items = document.querySelectorAll(FEED_ITEM_SELECTOR);
    for (var j = 0; j < items.length; j++) {
      var item = items[j];
      if (item.getAttribute('data-mytube-adscan') === '1') continue;
      item.setAttribute('data-mytube-adscan', '1');

      var labels = item.querySelectorAll('span, div[role="text"]');
      var limit = labels.length < 40 ? labels.length : 40;
      for (var k = 0; k < limit; k++) {
        var text = (labels[k].textContent || '').trim().toLowerCase();
        if (text.length <= 14 && AD_BADGES.indexOf(text) !== -1) {
          hideElement(item);
          break;
        }
      }
    }
  }

  // ---------------------------------------------------------------------------
  // Preferred playback quality.
  // ---------------------------------------------------------------------------
  function getPreferredQuality() {
    try { return window.MyTubeNative.getPreferredVideoQuality(); } catch (e) { return 'auto'; }
  }

  function applyPreferredQuality(videoEl) {
    var quality = getPreferredQuality();
    if (!quality || quality === 'auto') return;
    if (videoEl && videoEl.getAttribute('data-mytube-quality-applied') === quality) return;

    var player = document.getElementById('movie_player');
    if (!player) return;
    try {
      if (typeof player.setPlaybackQualityRange === 'function') {
        player.setPlaybackQualityRange(quality, quality);
      }
      if (typeof player.setPlaybackQuality === 'function') {
        player.setPlaybackQuality(quality);
      }
      if (videoEl) videoEl.setAttribute('data-mytube-quality-applied', quality);
    } catch (e) {
      console.error('MyTube applyPreferredQuality failed', e);
    }
  }

  document.addEventListener('loadedmetadata', function(e) { applyPreferredQuality(e.target); }, true);
  document.addEventListener('playing', function(e) { applyPreferredQuality(e.target); }, true);

  // ---------------------------------------------------------------------------
  // Remember the user's last volume/mute, so each new video opens the same
  // way instead of resetting to full volume every time.
  //
  // Only for the video being watched: previews are muted by YouTube, and that's
  // neither for us to undo nor the user's preference to remember.
  // ---------------------------------------------------------------------------
  function isBeingWatched(videoEl) {
    if (!videoEl) return false;
    return onShortsPage() || (location.pathname === '/watch' && !!videoEl.closest('#movie_player'));
  }

  function applyPreferredVolume(videoEl) {
    if (!isBeingWatched(videoEl) || videoEl.getAttribute('data-mytube-volume-applied') === '1') return;
    try {
      var volume = window.MyTubeNative.getPreferredVolume();
      var muted = window.MyTubeNative.isPreferredMuted();
      if (typeof volume === 'number' && volume >= 0 && volume <= 1) videoEl.volume = volume;
      // Shorts have no button to turn the sound back on.
      videoEl.muted = !!muted && !onShortsPage();
      videoEl.setAttribute('data-mytube-volume-applied', '1');
    } catch (e) {}
  }

  // Not when it's the page that changed it: a video that starts muted by itself
  // would otherwise leave all the next ones muted too. So only a press on the player
  // counts, and never on Shorts, where YouTube mutes videos while one is swiped away.
  var USER_CHANGE_WITHIN_MS = 1000;
  var lastLoadAt = 0;
  var lastTouchAt = 0;
  window.addEventListener('pointerdown', function(e) {
    // Sent by native to get into fullscreen, not by the user.
    if (Date.now() <= fullscreenArmedUntil) return;
    if (e.isTrusted && e.target.closest && e.target.closest('.player-container')) lastTouchAt = Date.now();
  }, true);
  document.addEventListener('loadstart', function(e) {
    lastLoadAt = Date.now();
    soundRestored = 0;
    try { keepUnlocked(); } catch (err) {}
    e.target.removeAttribute('data-mytube-volume-applied');
  }, true);

  function savePreferredVolume(videoEl) {
    if (!isBeingWatched(videoEl) || onShortsPage()) return;
    if (lastTouchAt < lastLoadAt || Date.now() - lastTouchAt > USER_CHANGE_WITHIN_MS) return;
    try { window.MyTubeNative.setPreferredVolume(videoEl.volume, videoEl.muted); } catch (e) {}
  }

  document.addEventListener('loadedmetadata', function(e) { applyPreferredVolume(e.target); }, true);
  document.addEventListener('volumechange', function(e) {
    savePreferredVolume(e.target);
    // Not at once: YouTube also mutes a Short for a moment while it's swiped away.
    if (e.target.muted) setTimeout(restoreSound, 300, e.target, 'volumechange');
  }, true);
  document.addEventListener('playing', function(e) { restoreSound(e.target, 'playing'); }, true);

  // YouTube can also mute a video after we set its sound, as it did with a Short that
  // was slow to load. Nobody asked for it, unless the player was touched since then.
  var MAX_SOUND_RESTORES = 3;
  var soundRestored = 0;
  function restoreSound(videoEl, when) {
    if (!videoEl.muted || videoEl.paused || !isBeingWatched(videoEl)) return;
    if (!onShortsPage()) {
      if (lastTouchAt >= lastLoadAt) return;
      try { if (window.MyTubeNative.isPreferredMuted()) return; } catch (e) { return; }
    }
    if (soundRestored >= MAX_SOUND_RESTORES) return;
    soundRestored++;
    var player = videoEl.closest('.html5-video-player');
    var byPlayer = '?';
    try {
      // The player remembers it too, and would mute the video again.
      byPlayer = player.isMuted();
      player.unMute();
    } catch (e) {}
    videoEl.muted = false;
    try {
      window.MyTubeNative.logDebug('MyTube[sound] restored at=' + when + ' afterLoad=' + (Date.now() - lastLoadAt) +
        ' playerMuted=' + byPlayer + ' shorts=' + onShortsPage() + ' times=' + soundRestored);
    } catch (e) {}
  }

  // "Tap to unmute", part two: should a video start that way after all (see keepUnlocked),
  // the sound we turn on is the video's, and the player goes on showing its button. That
  // button only tells the player, without a break.
  var UNMUTE_BUTTON = '.ytp-unmute';
  var UNMUTE_AGAIN_MS = 1000;
  var unmutePressedAt = 0;
  function pressUnmuteButton() {
    var button = document.querySelector(UNMUTE_BUTTON);
    if (!button || !button.getClientRects().length || Date.now() - unmutePressedAt < UNMUTE_AGAIN_MS) return;
    if (!onShortsPage()) {
      try { if (window.MyTubeNative.isPreferredMuted()) return; } catch (e) { return; }
    }
    unmutePressedAt = Date.now();
    button.click();
    try {
      window.MyTubeNative.logDebug('MyTube[sound] started muted, unlock=' + (unlockVideos ? 'found' : 'missing') +
        ' shorts=' + onShortsPage() + ' button gone=' + !button.getClientRects().length);
    } catch (e) {}
  }

  var POST_SELECTOR = 'ytm-backstage-post-thread-renderer, ytm-backstage-post-renderer, ytm-post-multi-image-renderer, ytm-shared-post-renderer';
  var ITEM_WRAPPER_SELECTOR = 'ytm-rich-section-renderer, ytm-rich-item-renderer, ytm-item-section-renderer > div';

  function applyFilter() {
    var hide = hideEnabled;
    var posts = document.querySelectorAll(POST_SELECTOR);
    for (var i = 0; i < posts.length; i++) {
      var el = posts[i];
      var wrapper = el.closest(ITEM_WRAPPER_SELECTOR) || el;
      if (hide) {
        wrapper.style.setProperty('display', 'none', 'important');
        wrapper.setAttribute('data-mytube-hidden', '1');
      } else if (wrapper.getAttribute('data-mytube-hidden') === '1') {
        wrapper.style.removeProperty('display');
        wrapper.removeAttribute('data-mytube-hidden');
      }
    }
  }

  // ---------------------------------------------------------------------------
  // Look of the home page, with large cards or a compact list (HomeLayout.kt),
  // and of the page of a video. Only on those two, whose markup is what was
  // checked; if YouTube changes it, this simply stops having an effect. The
  // player and the header are left alone: forcing their size broke the video.
  // ---------------------------------------------------------------------------
  var HOME_ATTRIBUTE = 'data-mytube-home';
  var WATCH_ATTRIBUTE = 'data-mytube-watch';
  var CHIP = 'ytm-chip-cloud-chip-renderer';

  function chipCss(page) {
    return page + '.chip-bar-contents { --chip-bar-chip-gap: 6px; }' +
      page + CHIP + ' .chip-container { border-radius: 16px; }';
  }
  var HOME_CSS = (function() {
    var item = 'ytm-rich-item-renderer.rich-item-single-standard-column';
    var all = 'html[' + HOME_ATTRIBUTE + '] ';
    var cards = 'html[' + HOME_ATTRIBUTE + '="cards"] ' + item;
    var list = 'html[' + HOME_ATTRIBUTE + '="list"] ' + item;
    return [
      chipCss(all),
      // As little as possible above the first video: 40px for the categories, not 50.
      all + '.rich-grid-sticky-header { margin-bottom: 40px !important; }',
      all + '.rich-grid-sticky-header .chip-bar-contents { height: 40px; }',
      all + '.rich-grid-sticky-header ' + CHIP + ' { padding: 2px 0 6px; }',
      all + '.rich-grid-sticky-header ' + CHIP + '.more-drawer { margin-left: 12px; }',
      all + '.rich-grid-sticky-header ytm-chip-divider-renderer { display: none; }',
      all + '.rich-grid-renderer-contents > ytm-rich-section-renderer:first-child { padding-top: 0; }',
      all + 'ytm-rich-section-renderer .ytShelfHeaderLayoutHost { min-height: 40px; padding-top: 0; padding-bottom: 4px; }',
      all + item + ' { padding-left: 12px; padding-right: 12px; box-sizing: border-box; }',
      all + item + ' .ytLockupViewModelMetadata { margin-left: 0; margin-right: 0; }',
      all + item + ' yt-thumbnail-view-model { border-radius: 16px; overflow: hidden; }',
      cards + ' .ytLockupMetadataViewModelTitle { font-size: 17px; line-height: 23px; }',
      list + ' { padding-top: 8px; padding-bottom: 8px; }',
      list + ' .ytLockupViewModelWrapper { margin-bottom: 0; }',
      list + ' .ytLockupViewModelVertical { flex-direction: row; }',
      list + ' .ytLockupViewModelContentImage { flex: 0 0 42%; width: 42%; padding: 0 12px 0 0; align-items: flex-start; box-sizing: border-box; }',
      list + ' yt-thumbnail-view-model { width: 100%; border-radius: 12px; }',
      list + ' .ytLockupViewModelMetadata { flex: 1 1 0%; }',
      list + ' .ytLockupMetadataViewModelAvatar { display: none; }',
      list + ' .ytLockupMetadataViewModelTitle { font-size: 15px; line-height: 20px; -webkit-line-clamp: 3; }',
      list + ' .ytContentMetadataViewModelMetadataText { overflow: hidden; text-overflow: ellipsis; max-width: 100%; }'
    ].join('\n');
  })();

  // The Cast button, as part of YouTube's own search button and to the left of it. So it
  // comes, moves and goes in the same frame as the rest of the header, which nothing
  // drawn over the page or added to it afterwards does. Its icon waits for the search
  // icon, which YouTube puts in the button a moment later. See onCastTouch for presses.
  var CAST_ATTRIBUTE = 'data-mytube-cast';
  var CAST_ANCHOR = 'ytm-mobile-topbar-renderer button.topbar-button-search-button, .ytTopBarViewModelSearchButton button';
  var CAST_PX = 48;
  function svgUrl(content) {
    return 'url("data:image/svg+xml,' + encodeURIComponent(
      '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">' + content + '</svg>') + '")';
  }
  var CAST_CSS = (function() {
    function icon(more) {
      return svgUrl(
        '<path fill="none" stroke="#000" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" d="M3 8.5V6.5C3 5.67 3.67 5 4.5 5H19.5C20.33 5 21 5.67 21 6.5V17.5C21 18.33 20.33 19 19.5 19H14.5M3 15.5C4.93 15.5 6.5 17.07 6.5 19M3 12C6.87 12 10 15.13 10 19"/>' +
        '<path d="M2.9 18.1a1 1 0 1 0 0.01 0z' + more + '"/>');
    }
    var button = 'html[' + CAST_ATTRIBUTE + '] :is(' + CAST_ANCHOR + ')';
    return [
      button + ' { position: relative; margin-left: ' + CAST_PX + 'px; }',
      button + ':has(svg)::before { content: ""; position: absolute; left: -' + CAST_PX + 'px; top: 0; ' +
        'width: ' + CAST_PX + 'px; height: 100%; background: currentColor; ' +
        '-webkit-mask: var(--mytube-cast-icon) center / 24px no-repeat; }',
      // On the "You" page the settings go third from the right, so that the other two are
      // where they are on Home. 40px wide, unlike them. The menu of other pages stays last:
      // the user tried it there and didn't like it.
      '.topbar-button-search-button + .icon-settings { order: -1; margin: 0 4px; }',
      // "Open App", on some pages, left of them all.
      '.mobile-topbar-header-content > .mobile-topbar-header-sign-in-button { order: -2; }',
      '.mobile-topbar-header-content > .mobile-topbar-title { order: -3; }',
      'html { --mytube-cast-icon: ' + icon('') + '; }',
      'html[' + CAST_ATTRIBUTE + '="connected"] { --mytube-cast-icon: ' + icon('M6 8H18V16H12.6C11.6 13 9.2 10.6 6 9.6z') + '; }'
    ].join('\n');
  })();

  // YouTube lights up a video's card as soon as it's touched, with a background and an
  // outline, and puts it out when that turns out to be the start of a scroll: so they
  // flicker all the time. Only the looks go, as the element also handles presses; the
  // buttons on a card keep theirs.
  var CARD_PRESS_CSS =
    ':is([class*="LockupViewModel"], ytm-media-item, ytm-video-with-context-renderer, ytm-rich-item-renderer) ' +
    'yt-touch-feedback-shape:not([class*="ButtonShape"] *, button *) > ' +
    ':is(.ytSpecTouchFeedbackShapeFill, .ytSpecTouchFeedbackShapeStroke) { visibility: hidden !important; }';

  // What this page is to the mini player (MiniPlayer.kt):
  // 'page' the player's, in full; 'mini' the same, in the bar at the bottom;
  // 'browse' the one behind it, without a video in the bar; 'browse-mini' with one;
  // 'none' a page that has nothing to do with it.
  var miniState = 'none';
  var queuedIds = [];
  try {
    miniState = window.MyTubeNative.getMiniState() || 'none';
    queuedIds = (window.MyTubeNative.getQueuedIds() || '').split(' ').filter(Boolean);
  } catch (e) {}
  function browsing() { return miniState.indexOf('browse') === 0; }

  // YouTube's app has an arrow on the video, along with the other controls, to minimize it,
  // and the queue in the menu of each video. Both are drawn by CSS, as part of elements of
  // YouTube's, which would remove any that it doesn't know. See onDrawnTouch for presses.
  var MINI_ATTRIBUTE = 'data-mytube-mini';
  // 'add' or 'remove', while the last button pressed was on a video that can be queued.
  var MENU_ATTRIBUTE = 'data-mytube-menu';
  var VIDEO_ANCHOR = 'a:is(.media-item-thumbnail-container, .ytLockupViewModelContentImage, .YtmCompactMediaItemImage)[href*="/watch?"]';
  var CONTROLS = '#player-control-overlay';
  var MENU = '.ytSpecBottomSheetLayoutBottomSheetContent';
  var ARROW_PX = 48;
  var MENU_ROW_PX = 48;
  var MINI_CSS = (function() {
    var watch = 'html[' + MINI_ATTRIBUTE + '="page"][' + WATCH_ATTRIBUTE + '] ';
    var menu = 'html[' + MENU_ATTRIBUTE + '] ' + MENU;
    var stroke = '<path fill="none" stroke="#fff" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" d="';
    return [
      watch + CONTROLS + '.fadein:not(:fullscreen *)::before { content: ""; position: absolute; z-index: 5; left: 0; top: 0; ' +
        'width: ' + ARROW_PX + 'px; height: ' + ARROW_PX + 'px; background: ' + svgUrl(stroke + 'M5 9L12 16L19 9"/>') + ' center / 26px no-repeat; }',
      menu + ' { position: relative; --mytube-menu-start: 12px; --mytube-menu-gap: 12px; }',
      // YouTube has two kinds of menu, with slightly different margins.
      menu + ':has(yt-list-view-model) { --mytube-menu-start: 24px; --mytube-menu-gap: 16px; }',
      menu + '::before { content: "Προσθήκη στην ουρά"; display: block; height: ' + MENU_ROW_PX + 'px; line-height: ' + MENU_ROW_PX + 'px; ' +
        'padding-left: calc(var(--mytube-menu-start) + 24px + var(--mytube-menu-gap)); font-size: 16px; color: #0f0f0f; }',
      'html[' + MENU_ATTRIBUTE + '="remove"] ' + MENU + '::before { content: "Αφαίρεση από την ουρά"; }',
      menu + '::after { content: ""; position: absolute; left: var(--mytube-menu-start); top: 12px; width: 24px; height: 24px; background: #0f0f0f; ' +
        '-webkit-mask: ' + svgUrl('<path d="M3 6H17V7.8H3zM3 11H17V12.8H3zM3 16H12V17.8H3zM15 14.5V21.5L21 18z"/>') + ' center / 24px no-repeat; }',
      // At the top of a video's page YouTube has the header see-through, and sometimes leaves it
      // so while scrolled. Always filled, with the color it has there otherwise in both themes.
      'html[' + WATCH_ATTRIBUTE + '] #header-bar .mobile-topbar-header { background-color: #0f0f0f !important; }',
      '@media (prefers-color-scheme: dark) { ' + menu + '::before { color: #f1f1f1; } ' + menu + '::after { background: #f1f1f1; } }',
      // So that the end of a list can be scrolled clear of the bar.
      'html[' + MINI_ATTRIBUTE + '="browse-mini"] ytm-app { padding-bottom: 64px; }',
      // Too small for these. The buttons in them can still be pressed by a script.
      'html[' + MINI_ATTRIBUTE + '="mini"] #player-control-container { visibility: hidden !important; }',
      'html[' + MINI_ATTRIBUTE + '="mini"] #player-control-container * { visibility: hidden !important; }'
    ].join('\n');
  })();

  // '' without a TV, 'paired' or 'connected'.
  var castState = '';
  try { castState = window.MyTubeNative.getCastState() || ''; } catch (e) {}
  window.__mytubeSetCastState = function(state) {
    castState = state;
    applyCast();
  };
  function applyCast() {
    // Outside of videos only for those who have a TV, and to choose it before the video.
    var shown = castState || location.pathname === '/watch' || onShortsPage();
    setRootAttribute(CAST_ATTRIBUTE, shown && location.pathname !== '/select_site' ? castState || 'none' : null);
    setRootAttribute(MINI_ATTRIBUTE, miniState === 'none' ? null : miniState);
  }

  // What's pressed is the search button, but to the left of where it starts.
  function onCastTouch(e) {
    var button = e.target && e.target.closest && e.target.closest(CAST_ANCHOR);
    if (!button || !document.documentElement.hasAttribute(CAST_ATTRIBUTE)) return;
    var x = (e.changedTouches ? e.changedTouches[0] : e).clientX;
    var left = button.getBoundingClientRect().left;
    if (x >= left || x < left - CAST_PX) return;
    e.stopImmediatePropagation();
    if (e.type !== 'click') return;
    e.preventDefault();
    try { window.MyTubeNative.openCast(); } catch (err) {}
  }
  ['touchstart', 'touchend', 'pointerdown', 'pointerup', 'mousedown', 'mouseup', 'click'].forEach(function(type) {
    window.addEventListener(type, onCastTouch, { capture: true, passive: type !== 'click' });
  });

  // Portrait only: sideways, the player takes up the page.
  var WATCH_CSS = (function() {
    var all = 'html[' + WATCH_ATTRIBUTE + '] ';
    var bar = all + '.ytCompactifyVideoActionBarViewModel';
    var channel = bar + 'ChannelBarContainer ';
    var related = all + 'ytm-single-column-watch-next-results-renderer lazy-list ytm-video-with-context-renderer ytm-media-item';
    return '@media (orientation: portrait) {' + [
      chipCss(all),
      all + '.ytVideoMetadataViewModelTitle { font-size: 20px; line-height: 26px; }',
      all + '.ytVideoMetadataViewModelTitle > span { white-space: normal; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; }',
      // The channel on a row of its own, above the buttons.
      bar + 'Host { flex-wrap: wrap; height: auto; padding: 6px 16px 10px; row-gap: 10px; }',
      bar + 'ChannelBarContainer { flex: 1 0 100%; min-width: 0; }',
      channel + '.ytCompactChannelBarViewModelHost { flex: 1 1 0%; }',
      channel + '.ytCompactChannelBarViewModelButtons { margin-left: 12px; }',
      // YouTube only shows the picture here; the name and subscribers are in its label.
      channel + '.ytChannelBarHeaderViewModelHostShowOnlyAvatar::after { content: attr(aria-label); flex: 1 1 0%; min-width: 0; margin-left: 4px; font-size: 15px; line-height: 20px; font-weight: 500; display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; }',
      channel + '.ytSubscribeButtonViewModelContainer .ytSpecButtonShapeNextHost { height: 40px; border-radius: 20px; }',
      bar + 'ActionButtons { flex: 1 0 100%; justify-content: flex-start; gap: 8px; }',
      bar + 'ActionButton { flex: 1 1 auto; margin: 0; border-radius: 24px; background: rgba(128, 128, 128, 0.18); }',
      // YouTube hides the buttons that don't fit, and has to be able to go on doing so.
      bar + 'ActionButton.ytCompactifyVideoActionBarViewModelHidden { display: none; }',
      all + '.ytVideoMetadataCarouselViewModelHost { border-radius: 20px; padding: 14px 16px; }',
      related + ' { display: flex; margin: 0; padding: 8px 12px; }',
      related + ' .media-item-thumbnail-container { flex: 0 0 42%; width: 42%; }',
      related + ' .video-thumbnail-container-large { padding: 0 0 56.25%; border-radius: 12px; overflow: hidden; }',
      related + ' .media-item-details { flex: 1 1 0%; margin: 0 0 0 12px; }',
      related + ' .media-channel { display: none; }',
      related + ' .media-item-info { margin-left: 0; }',
      related + ' .media-item-metadata { margin-top: 0; }',
      related + ' .media-item-headline { font-size: 15px; line-height: 20px; -webkit-line-clamp: 3; max-height: none; }'
    ].join('\n') + '}';
  })();

  var THREADED_ATTRIBUTE = 'data-mytube-threaded';
  var DEPTH_ATTRIBUTE = 'data-mytube-depth';
  var COMMENTS_HANDLE = '.engagement-panel-section-list-header-wrapper, .engagement-panel-section-list-header, .engagement-panel-drag-container, .engagement-panel-drag-line';
  var COMMENTS_LIST = '.engagement-panel-content-wrapper';
  // The panel opens empty, and gets its comments a moment later. Until then only the
  // button that was pressed tells them from the description.
  var COMMENTS_PRESSED = 'html[data-mytube-comments-pressed]';
  var SHORT_COMMENTS = 'body.page-shorts[engagement-panel-open] ytm-engagement-panel.is-shorts-style:is(' +
    COMMENTS_PRESSED + ' *, :has(ytm-comments-header-renderer))';

  // Comments, wherever they open. The name stands out and is next to its date, with
  // the text clear of it; a press on the name is handled further down.
  var COMMENTS_CSS = (function() {
    // With html, to win over YouTube's own rules, which can load after these.
    var part = 'html .YtmCommentRenderer';
    var thread = '.YtmCommentThreadRendererHost';
    // YouTube has a layout with replies under replies too, with lines to draw between them.
    var flat = thread + ':not(.YtmCommentThreadRendererSubThreadsEnabled)';
    return [
      part + 'Header { justify-content: flex-start; align-items: center; }',
      part + 'Title { font-size: 14px; line-height: 20px; font-weight: 600; margin-right: 0; padding: 2px 8px 6px 0; }',
      part + 'Title:not([is-owner="true"]) { color: inherit; }',
      part + 'Title[is-owner="true"] { padding: 1px 8px; margin: 2px 8px 6px 0; }',
      part + 'PublishedTime { flex-shrink: 0; font-size: 12px; line-height: 20px; padding: 2px 0 6px; color: inherit; opacity: 0.6; }',
      // Four whole lines before "Read more". YouTube lifts the limit once it's pressed.
      part + 'Text { font-size: 15px; line-height: 21px; max-height: 84px; margin: 0 0 4px; }',
      part + 'Icons { width: 52px; justify-content: flex-start; }',
      // The creator's heart falls under the buttons in YouTube's own layout, and leaves a gap.
      'html ytm-creator-heart-renderer { align-self: center; }',
      'html .YtmCreatorHeartRendererHeartWrapper { display: flex; height: 16px; }',
      '.shortsLockupViewModelHostMetadataTitle[data-mytube-title]:not([data-mytube-title=""])::before { content: attr(data-mytube-title); ' +
        'display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; overflow-wrap: anywhere; ' +
        'color: #fff; font-size: 14px; line-height: 19px; font-weight: 500; text-shadow: 0 0 4px rgba(0, 0, 0, 0.8); }',
      // Over a Short they cover all of it, and come up from the bottom in one go.
      SHORT_COMMENTS + ' { top: var(--mytube-comments-top, 0px) !important; ' +
        'height: calc(100% - var(--mytube-comments-top, 0px)) !important; transition: top 0.2s ease-out, height 0.2s ease-out; }',
      SHORT_COMMENTS + '[data-mytube-dragging] { transition: none; }',
      '@keyframes mytube-comments-up { from { transform: translateY(100%); } }',
      COMMENTS_PRESSED + ' body.page-shorts ytm-engagement-panel.is-shorts-style { animation: mytube-comments-up 0.25s ease-out; }',
      SHORT_COMMENTS + ' :is(' + COMMENTS_HANDLE + ') { touch-action: none; }',
      // At the top of the list a finger going down isn't scrolling, so its moves come to us.
      SHORT_COMMENTS + ' ' + COMMENTS_LIST + ':not([data-mytube-scrolled]) { touch-action: pan-down; }',
      flat + ' { padding: 10px 12px; }',
      flat + ' .comment-icon { width: 40px; height: 40px; }',
      flat + ' ytm-comment-replies-renderer { margin: 0 0 0 48px; }',
      flat + ' ytm-comment-replies-renderer .comment-icon { width: 28px; height: 28px; }',
      // Moved with CSS only: the elements stay where YouTube put them.
      '[' + THREADED_ATTRIBUTE + '] { display: flex !important; flex-direction: column; }',
      '[' + THREADED_ATTRIBUTE + '] > * { order: 9999; }',
      '[' + DEPTH_ATTRIBUTE + '] { position: relative; }',
      [1, 2, 3].map(function(depth) {
        return '[' + DEPTH_ATTRIBUTE + '="' + depth + '"] { margin-left: ' + depth * 28 + 'px; }';
      }).join('\n'),
      '[' + DEPTH_ATTRIBUTE + ']:not([' + DEPTH_ATTRIBUTE + '="0"])::before { content: ""; position: absolute; left: -15px; top: 0; bottom: 0; width: 2px; border-radius: 1px; background: rgba(128, 128, 128, 0.45); }'
    ].join('\n');
  })();

  // Where a reply is written. YouTube opens it in the middle, over a darkened page;
  // here it is a strip at the bottom, and the comments can be read and scrolled.
  var REPLY_INPUT = '.YtmCommentReplyDialogRendererInput';
  var REPLYING_ATTRIBUTE = 'data-mytube-replying';
  var REPLY_CSS = (function() {
    var box = '.dialog-container:has(' + REPLY_INPUT + ')';
    var layout = box + ' .ytSpecDialogLayout';
    return [
      box + ' { margin: 0; align-items: flex-end; pointer-events: none; }',
      box + ' ytw-scrim { display: none; }',
      box + ' > dialog { pointer-events: auto; width: 100%; max-width: none; margin: 0; border-radius: 20px 20px 0 0; box-shadow: 0 -4px 16px rgba(0, 0, 0, 0.4); }',
      // YouTube changes these two by the height of the screen, so also with the keyboard.
      layout + 'Host { width: 100% !important; max-width: none !important; }',
      layout + 'Container { display: flex !important; flex-direction: column !important; padding: 8px 12px 12px; }',
      layout + 'ContentInner { padding: 0; }',
      layout + 'Footer { order: -1; flex-wrap: nowrap; align-items: center; margin: 0; padding: 0 0 8px; }',
      layout + 'Footer::before { content: attr(data-mytube-reply-to); flex: 1 1 0%; min-width: 0; padding: 0 4px; font-size: 14px; font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }',
      box + ' .dialog-flex-button { flex: 0 0 auto; }',
      layout + 'Button { padding: 0 0 0 8px; }',
      box + ' ' + REPLY_INPUT + ' { display: block; box-sizing: border-box; width: 100%; height: auto; min-height: 56px; max-height: 104px; field-sizing: content; margin: 0; padding: 8px 12px; border-radius: 12px; resize: none; font-size: 15px; line-height: 20px; }',
      // So that the last comments can be scrolled clear of it too.
      'html[' + REPLYING_ATTRIBUTE + '] .engagement-panel-content-wrapper { padding-bottom: 160px; }',
      // The keyboard leaves little room for them.
      'html[' + REPLYING_ATTRIBUTE + '] .engagement-panel-section-list-header { display: none; }'
    ].join('\n');
  })();

  // What the user chose to hide (HideableElement.kt), as CSS so that nothing flashes
  // on screen first. Each is a rule of its own: one that a WebView can't read
  // doesn't take the others with it.
  var HIDE_ATTRIBUTE = 'data-mytube-hide';
  var HIDE_CSS = [
    ['tags', HOME_ATTRIBUTE, '.rich-grid-sticky-header'],
    ['home-shorts', HOME_ATTRIBUTE, 'ytm-rich-section-renderer:has(ytm-shorts-lockup-view-model)'],
    ['shorts-tab', '', 'ytm-pivot-bar-item-renderer:has(.pivot-shorts)'],
    ['comments', WATCH_ATTRIBUTE, 'ytm-item-section-renderer:has(comments-entry-point-teaser-view-model)'],
    ['related', WATCH_ATTRIBUTE, 'ytm-item-section-renderer[section-identifier="related-items"]']
  ].map(function(rule) {
    return 'html[' + HIDE_ATTRIBUTE + '~="' + rule[0] + '"]' + (rule[1] && '[' + rule[1] + ']') +
      ' ' + rule[2] + ' { display: none !important; }';
  }).concat(
    // Without the tags, the first video would touch the header.
    'html[' + HIDE_ATTRIBUTE + '~="tags"][' + HOME_ATTRIBUTE + '] .rich-grid-renderer-contents { padding-top: 8px; }'
  ).join('\n');

  // YouTube's own settings button, in the header of the "You" page, opens the app's
  // settings; those have a row that leads to YouTube's, whose back arrow then has to
  // return to the app's.
  window.addEventListener('click', function(event) {
    var target = event.target;
    if (!target || !target.closest) return;
    var taken = false;
    try {
      if (target.closest('ytm-mobile-topbar-renderer a[href^="/select_site"]')) {
        window.MyTubeNative.openSettings();
        taken = true;
      } else if (location.pathname === '/select_site' && target.closest('.mobile-topbar-back-arrow')) {
        taken = window.MyTubeNative.leaveYouTubeSettings();
      } else if (findReplyInput() && target.closest('ytm-comment-renderer, .YtmCommentSimpleboxRendererHost')) {
        // Would open a menu or leave the page, and lose what has been written.
        taken = !target.closest('.YtmCommentRendererExpand');
      } else if (target.closest('.YtmCommentRendererTitle')) {
        // Only the picture leads to the channel; the name is part of the comment.
        var channel = target.closest('ytm-comment-renderer').querySelector('a.YtmCommentRendererIconContainer');
        if (channel) {
          if (!openChannelOver(channel)) channel.click();
          taken = true;
        }
      } else {
        var link = target.closest('ytm-comment-renderer a[href]');
        taken = !!link && openChannelOver(link);
      }
      if (!taken && target.closest('ytm-comment-renderer')) commentPressed = target.closest('ytm-comment-renderer');
      if (target.closest('.YtmCommentSimpleboxRendererHost')) commentPressed = null;
    } catch (e) {}
    if (!taken) return;
    event.preventDefault();
    event.stopImmediatePropagation();
  }, true);

  // Over this page, which stays as it is with its comments. See ChannelPage.kt.
  function openChannelOver(link) {
    if (!onShortsPage() && location.pathname !== '/watch') return false;
    try { return window.MyTubeNative.openChannel(link.href) === true; } catch (e) { return false; }
  }

  function setRootAttribute(name, value) {
    setIfChanged(document.documentElement, name, value);
  }

"""

    private const val SECOND_HALF = """
  // ---------------------------------------------------------------------------
  // Replies. YouTube lists them all in a row by date. One that answers another
  // starts with its author's name, so it can go under the last thing that author
  // wrote before it. Those without a name stay at the first level: YouTube only
  // sends how many answers a reply has, not which they are, and a wrong guess is
  // worse than none.
  // ---------------------------------------------------------------------------
  function applyReplies() {
    var lists = document.querySelectorAll('ytm-comment-replies-renderer');
    for (var i = 0; i < lists.length; i++) arrangeReplies(lists[i]);
  }

  function arrangeReplies(list) {
    // YouTube's own layout with replies under replies needs no help.
    if (list.closest('.YtmCommentThreadRendererSubThreadsEnabled')) return;
    var replies = [];
    for (var c = list.firstElementChild; c; c = c.nextElementSibling) {
      if (c.localName === 'ytm-comment-renderer') replies.push(c);
    }
    if (!replies.length) return;

    var lastBy = {};
    var root = list.parentElement && list.parentElement.querySelector('ytm-comment-renderer');
    if (root && !list.contains(root)) lastBy[authorOf(root)] = null;
    var children = replies.map(function() { return []; });
    var signatures = replies.map(signatureOf);
    var top = [];
    replies.forEach(function(reply, i) {
      var name = separateMention(reply, Object.keys(lastBy));
      var parent = name ? lastBy[name] : null;
      var known = knownParent(signatures[i]);
      if (known) {
        var at = signatures.indexOf(known);
        // The comment that all of these are for isn't among them.
        if (at >= 0 && at !== i) parent = at;
        else if (root && signatureOf(root) === known) parent = null;
      }
      (parent === null ? top : children[parent]).push(i);
      lastBy[authorOf(reply)] = i;
    });

    var order = 0;
    var placed = {};
    function place(indices, depth) {
      indices.forEach(function(i) {
        if (placed[i]) return;
        placed[i] = true;
        setIfChanged(replies[i], DEPTH_ATTRIBUTE, threadedReplies ? String(Math.min(depth, 3)) : null);
        var position = threadedReplies ? String(order++) : '';
        if (replies[i].style.order !== position) replies[i].style.order = position;
        place(children[i], depth + 1);
      });
    }
    place(top, 0);
    // None is left out, should two ever be for each other.
    place(replies.map(function(reply, i) { return i; }), 0);
    setIfChanged(list, THREADED_ATTRIBUTE, threadedReplies ? '' : null);
  }

  // The comments of a Short open over all of it. Dragged down by their header they
  // first stop where YouTube would open them, with the video above, and then close;
  // one long drag closes them at once. So does a long one on the list, when it's at
  // its top and there is nothing to scroll.
  var COMMENTS_HALF = '30%';
  var LONG_DRAG = 0.25;
  var commentsDrag = null;

  function commentsTop(panel) {
    return panel.style.getPropertyValue('--mytube-comments-top') || '0px';
  }

  function setCommentsTop(panel, top) {
    panel.style.setProperty('--mytube-comments-top', top);
  }

  window.addEventListener('click', function(e) {
    if (!e.target.closest || e.target.closest('ytm-engagement-panel')) return;
    var button = e.target.closest('reel-action-bar-view-model > button-view-model');
    // Likes have an element of their own, so comments are the first plain button.
    var pressed = !!button && button === button.parentElement.querySelector(':scope > button-view-model');
    document.documentElement.toggleAttribute('data-mytube-comments-pressed', pressed);
  }, true);

  document.addEventListener('scroll', function(e) {
    var list = e.target;
    if (list.matches && list.matches(COMMENTS_LIST)) list.toggleAttribute('data-mytube-scrolled', list.scrollTop > 0);
  }, { capture: true, passive: true });

  window.addEventListener('touchstart', function(e) {
    commentsDrag = null;
    var panel = e.touches.length === 1 && e.target.closest && e.target.closest(SHORT_COMMENTS);
    if (!panel) return;
    var byHeader = !!e.target.closest(COMMENTS_HANDLE);
    var list = e.target.closest(COMMENTS_LIST);
    if (!byHeader && (!list || list.scrollTop > 0 || e.target === document.activeElement)) return;
    commentsDrag = {
      panel: panel, byHeader: byHeader, x: e.touches[0].clientX, y: e.touches[0].clientY,
      top: panel.getBoundingClientRect().top, from: commentsTop(panel), moved: 0, started: false
    };
  }, { capture: true, passive: true });

  window.addEventListener('touchmove', function(e) {
    var drag = commentsDrag;
    if (!drag) return;
    drag.moved = e.touches[0].clientY - drag.y;
    if (!drag.started) {
      var sideways = Math.abs(e.touches[0].clientX - drag.x);
      if (!drag.byHeader && (drag.moved < 0 || sideways > Math.max(8, drag.moved))) {
        commentsDrag = null;
        return;
      }
      if (Math.abs(drag.moved) < 8) {
        if (drag.byHeader) e.stopImmediatePropagation();
        return;
      }
      drag.started = true;
      drag.panel.setAttribute('data-mytube-dragging', '');
    }
    // YouTube would close them, however little they were dragged.
    e.stopImmediatePropagation();
    setCommentsTop(drag.panel, Math.max(0, drag.top + drag.moved) + 'px');
  }, { capture: true, passive: true });

  function closeComments(panel) {
    setCommentsTop(panel, '100%');
    setTimeout(function() {
      var button = panel.querySelector('.close-button button');
      if (button) button.click();
    }, 200);
  }

  function endCommentsDrag(e) {
    var drag = commentsDrag;
    commentsDrag = null;
    if (!drag || !drag.started) return;
    e.stopImmediatePropagation();
    drag.panel.removeAttribute('data-mytube-dragging');
    var isLong = drag.moved > window.innerHeight * LONG_DRAG;
    var half = drag.from === COMMENTS_HALF;
    if (e.type === 'touchcancel') {
      setCommentsTop(drag.panel, drag.from);
    } else if (isLong || (drag.byHeader && half && drag.moved > 40)) {
      closeComments(drag.panel);
    } else if (drag.byHeader && !half && drag.moved > 40) {
      setCommentsTop(drag.panel, COMMENTS_HALF);
    } else if (drag.byHeader && half && drag.moved < -40) {
      setCommentsTop(drag.panel, '0px');
    } else {
      setCommentsTop(drag.panel, drag.from);
    }
    reportShortPanel();
  }
  window.addEventListener('touchend', endCommentsDrag, { capture: true, passive: true });
  window.addEventListener('touchcancel', endCommentsDrag, { capture: true, passive: true });

  // The Cast button is the app's, so it would be on top of the comments.
  var shortPanelOpen = false;
  var SHORT_PANEL = 'body.page-shorts[engagement-panel-open] ytm-engagement-panel.is-shorts-style';
  function reportShortPanel() {
    var open = !!document.querySelector(SHORT_PANEL);
    if (open !== shortPanelOpen) {
      shortPanelOpen = open;
      try { window.MyTubeNative.setShortPanelOpen(open); } catch (e) {}
    }
  }

  // If asked for in Settings, a Short is paused when its comments are opened, and stays so after
  // they're closed, until it's pressed. Not just a pause at the opening: on a phone the video
  // was seen as paused right then, and played on. So while held, whatever starts by itself
  // is paused again.
  var HOLD_AFTER_CLOSE_MS = 3000;
  var HOLD_CHECKS_MS = [400, 1200, 2500];
  var shortCommentsOpen = false;
  var shortHold = null;
  // Not on the comments themselves: reading them isn't asking for the video.
  var lastPressOutsideCommentsAt = 0;
  window.addEventListener('pointerdown', function(e) {
    if (e.isTrusted && !(e.target.closest && e.target.closest('ytm-engagement-panel'))) {
      lastPressOutsideCommentsAt = Date.now();
    }
  }, true);

  function logPause(text) {
    try { window.MyTubeNative.logDebug('MyTube[pause] ' + text); } catch (e) {}
  }

  // Through YouTube's player where there is one, as it has its own idea of whether it's playing.
  function pauseShort(video) {
    var player = playerOf(video);
    if (player && player.pauseVideo) player.pauseVideo();
    if (!video.paused) video.pause();
  }

  // False once the user has had their say, or has gone elsewhere.
  function stillHolding() {
    if (!shortHold) return false;
    if (shortHold.path !== location.pathname || lastPressOutsideCommentsAt > shortHold.at) {
      shortHold = null;
      return false;
    }
    return true;
  }

  function holdVideo(video, how) {
    logPause(how + ' after ' + (Date.now() - shortHold.at) + 'ms, paused');
    pauseShort(video);
  }

  // Every one of them: which one is on screen isn't to be relied on.
  function holdAll(how) {
    if (!stillHolding()) return;
    var videos = document.querySelectorAll('video');
    for (var i = 0; i < videos.length; i++) {
      if (!videos[i].paused) holdVideo(videos[i], how);
    }
  }

  document.addEventListener('playing', function(e) {
    if (stillHolding()) holdVideo(e.target, 'started');
  }, true);

  function pauseForComments() {
    var open = !!document.querySelector(SHORT_COMMENTS);
    if (open === shortCommentsOpen) return;
    shortCommentsOpen = open;
    if (open) {
      var videos = document.querySelectorAll('video');
      var playing = 0;
      for (var i = 0; i < videos.length; i++) playing += videos[i].paused ? 0 : 1;
      logPause('comments open, setting=' + pauseShortForComments + ' videos=' + videos.length + ' playing=' + playing);
      shortHold = null;
      if (!pauseShortForComments) return;
      var hold = shortHold = { path: location.pathname, at: Date.now() };
      holdAll('playing at the opening');
      HOLD_CHECKS_MS.forEach(function(after) {
        setTimeout(function() {
          if (shortHold === hold && shortCommentsOpen) holdAll('found playing');
        }, after);
      });
    } else if (stillHolding()) {
      // Closing them mustn't start it either, if the page has that in mind.
      var closed = shortHold = { path: location.pathname, at: Date.now() };
      setTimeout(function() {
        if (shortHold === closed) shortHold = null;
      }, HOLD_AFTER_CLOSE_MS);
    }
  }

  // On a channel's Shorts YouTube leaves the place of the title empty, and has it only
  // in the label for screen readers: "title, 11 thousand views - play Short".
  function applyShortTitles() {
    var titles = document.querySelectorAll('.shortsLockupViewModelHostMetadataTitle[aria-label]');
    for (var i = 0; i < titles.length; i++) {
      var label = titles[i].getAttribute('aria-label');
      var end = label.lastIndexOf(', ');
      var title = titles[i].textContent.trim() || end <= 0 ? '' : label.slice(0, end);
      if ((titles[i].getAttribute('data-mytube-title') || '') !== title) titles[i].setAttribute('data-mytube-title', title);
    }
  }

  // Android's back: closes what is open over a Short, one thing at a time. False if
  // there was nothing, for the app to go back as usual.
  var scrimPressed = null;
  window.__mytubeBack = function() {
    if (location.pathname === '/watch') return closeOnWatch();
    var panel = document.querySelector(SHORT_PANEL);
    if (!panel) return false;
    var reply = findReplyInput();
    var close = reply
      ? reply.closest('dialog').querySelector('.ytSpecDialogLayoutFooter button')
      : Array.prototype.filter.call(document.querySelectorAll('.ytWebScrimHiddenButton'), function(scrim) {
        // One that stayed after the last back doesn't close this way.
        return scrim !== scrimPressed && scrim.getClientRects().length && !scrim.closest('ytm-engagement-panel');
      })[0];
    if (!reply) scrimPressed = close || null;
    if (!close && panel.matches(SHORT_COMMENTS)) {
      closeComments(panel);
      return true;
    }
    close = close || panel.querySelector('.ytWebScrimHiddenButton, .close-button button');
    if (close) close.click();
    return !!close;
  };

  // The comment whose menu was opened last, which is the one being replied to.
  var commentPressed = null;
  var replyInput = null;
  function findReplyInput() {
    var input = document.querySelector(REPLY_INPUT);
    return input && input.closest('dialog') && input.getClientRects().length ? input : null;
  }

  function applyReplyBox() {
    var input = findReplyInput();
    if (input === replyInput) return;
    if (replyInput) rememberReply();
    replyInput = input;
    setRootAttribute(REPLYING_ATTRIBUTE, input ? '' : null);
    if (!input) return;
    var footer = input.closest('dialog').querySelector('.ytSpecDialogLayoutFooter');
    if (footer && commentPressed) footer.setAttribute('data-mytube-reply-to', '\u21aa ' + authorOf(commentPressed));
    repliedTo = commentPressed && commentPressed.isConnected ? signatureOf(commentPressed) : '';
    written = '';
    focusLogs = 0;
    mentionAuthor(input);
    showCommentPressed();
    // More than once: the menu it was opened from takes the focus back as it closes,
    // and the keyboard only opens once the WebView knows that there is a text box.
    [0, 150, 350].forEach(function(delay) {
      setTimeout(function() {
        if (input !== replyInput || !input.isConnected) return;
        if (document.activeElement !== input) input.focus({ preventScroll: true });
        try { window.MyTubeNative.showKeyboard(); } catch (e) {}
      }, delay);
    });
  }

  // YouTube's box starts empty, and a reply to a reply that doesn't name its author is one
  // to the whole conversation for everyone who reads it, as in YouTube's own app the name
  // is there from the start. It can be deleted.
  function mentionAuthor(input) {
    if (input.value || !commentPressed || !commentPressed.closest('ytm-comment-replies-renderer')) return;
    var name = authorOf(commentPressed);
    if (name.charAt(0) !== '@') return;
    // As if typed: the page only knows of what comes with an event.
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set.call(input, name + ' ');
    input.dispatchEvent(new Event('input', { bubbles: true }));
    try { input.setSelectionRange(input.value.length, input.value.length); } catch (e) {}
  }

  // Which comment each of the user's replies was for. YouTube doesn't say, and the name
  // leaves it open when its author has written more than one. By text, as they have no ids
  // on the page; kept for the next time the same comments are read.
  var OWN_REPLIES_KEY = 'mytube-own-replies';
  var OWN_REPLIES_MAX = 100;
  var REPLY_SHOWN_WITHIN_MS = 120000;
  var ownReplies = null;
  var repliedTo = '';
  var written = '';
  var justWritten = null;

  function compact(text) {
    return (text || '').replace(/[\s\u200b]+/g, '').slice(0, 200);
  }

  function signatureOf(comment) {
    var text = comment.querySelector('.YtmCommentRendererText');
    return authorOf(comment) + '|' + compact(text && text.textContent);
  }

  function readOwnReplies() {
    if (ownReplies) return ownReplies;
    try { ownReplies = origParse(localStorage.getItem(OWN_REPLIES_KEY)) || []; } catch (e) {}
    if (!Array.isArray(ownReplies)) ownReplies = [];
    return ownReplies;
  }

  // The box is gone: sent, or given up, in which case no such comment appears.
  function rememberReply() {
    if (repliedTo && compact(written)) justWritten = { text: compact(written), to: repliedTo, at: Date.now() };
    repliedTo = '';
    written = '';
  }

  /** The signature of the comment that the one with this [signature] is known to be for. */
  function knownParent(signature) {
    var text = signature.slice(signature.indexOf('|') + 1);
    if (justWritten && text === justWritten.text && Date.now() - justWritten.at < REPLY_SHOWN_WITHIN_MS) {
      var replies = readOwnReplies().filter(function(pair) { return pair[0] !== signature; });
      replies.push([signature, justWritten.to]);
      ownReplies = replies.slice(-OWN_REPLIES_MAX);
      justWritten = null;
      try { localStorage.setItem(OWN_REPLIES_KEY, origStringify(ownReplies)); } catch (e) {}
    }
    var found = readOwnReplies().filter(function(pair) { return pair[0] === signature; })[0];
    return found ? found[1] : '';
  }

  // While something is being written the keyboard stays, unless the user touches something
  // else or goes back. YouTube takes the focus away by itself after a while, and the
  // keyboard goes with it.
  var WRITING_INPUTS = REPLY_INPUT + ', .YtmCommentSimpleboxRendererReply';
  var TOUCH_MOVES_FOCUS_MS = 800;
  var MAX_FOCUS_RETURNS = 5;
  var lastTouchOutsideAt = 0;
  var focusReturns = 0;
  window.addEventListener('pointerdown', function(e) {
    if (!e.isTrusted || !e.target.matches) return;
    if (!e.target.matches(WRITING_INPUTS)) lastTouchOutsideAt = Date.now();
    else focusReturns = 0;
  }, true);
  document.addEventListener('input', function(e) {
    if (e.target === replyInput) written = replyInput.value;
    if (e.isTrusted) focusReturns = 0;
  }, true);
  // Better than taking it back, which closes and opens the keyboard: refuse it. The page
  // calls blur(), or focus() on something else, on a Short every so often.
  var MAX_FOCUS_LOGS = 8;
  var focusLogs = 0;

  function keptInput() {
    var input = document.activeElement;
    if (!input || !input.matches || !input.matches(WRITING_INPUTS)) return null;
    return Date.now() - lastTouchOutsideAt < TOUCH_MOVES_FOCUS_MS ? null : input;
  }

  // What led here, without the addresses of the scripts.
  function callers() {
    return String(new Error().stack).split('\n').slice(2, 6).map(function(line) {
      return line.trim().replace(/https?:\/\/[^\s)]*\//g, '').replace(/^at /, '');
    }).join(' < ');
  }

  function logFocus(what) {
    if (focusLogs >= MAX_FOCUS_LOGS) return;
    focusLogs++;
    try { window.MyTubeNative.logDebug('MyTube[reply] ' + what); } catch (e) {}
  }

  var blurElement = HTMLElement.prototype.blur;
  var focusElement = HTMLElement.prototype.focus;
  HTMLElement.prototype.blur = function() {
    if (this === keptInput()) return logFocus('blur refused, from ' + callers());
    return blurElement.apply(this, arguments);
  };
  HTMLElement.prototype.focus = function() {
    var input = keptInput();
    // Between the two places to write in, it may go.
    if (input && this !== input && !this.matches(WRITING_INPUTS)) {
      return logFocus('focus on ' + this.tagName + '.' + this.className + ' refused, from ' + callers());
    }
    return focusElement.apply(this, arguments);
  };

  document.addEventListener('focusout', function(e) {
    var input = e.target;
    if (!input.matches || !input.matches(WRITING_INPUTS) || Date.now() - lastTouchOutsideAt < TOUCH_MOVES_FOCUS_MS) return;
    // Lost some other way: at this point the stack still shows what did it, if a script.
    var inert = input.closest('[inert]');
    logFocus('focus lost, connected=' + input.isConnected + ' shown=' + !!input.getClientRects().length +
      ' inert=' + (inert ? inert.tagName : 'no') + ', from ' + callers());
    // Once the focus has settled. Still on it if it's the whole app that was left.
    setTimeout(function() {
      if (document.activeElement === input || !input.isConnected || !input.getClientRects().length) return;
      if (Date.now() - lastTouchOutsideAt < TOUCH_MOVES_FOCUS_MS || focusReturns >= MAX_FOCUS_RETURNS) return;
      focusReturns++;
      var other = document.activeElement;
      try {
        window.MyTubeNative.logDebug('MyTube[reply] focus taken by ' + (other ? other.tagName + '.' + other.className : 'nothing') +
          ', taken back ' + focusReturns);
      } catch (err) {}
      input.focus({ preventScroll: true });
      try { window.MyTubeNative.showKeyboard(); } catch (err) {}
    }, 50);
  }, true);

  /** Scrolls the comments so that the one being replied to is right above the box. */
  function showCommentPressed() {
    if (!replyInput || !replyInput.isConnected || !commentPressed || !commentPressed.isConnected) return;
    var scroller = commentPressed.closest('.engagement-panel-content-wrapper');
    if (!scroller) return;
    var hidden = commentPressed.getBoundingClientRect().bottom - replyInput.closest('dialog').getBoundingClientRect().top;
    if (hidden > 0) scroller.scrollTop += hidden;
  }
  // The keyboard makes the page shorter.
  window.addEventListener('resize', function() { requestAnimationFrame(showCommentPressed); });

  function authorOf(comment) {
    var link = comment.querySelector('a.YtmCommentRendererIconContainer');
    return (link && link.getAttribute('aria-label') || '').trim();
  }

  /**
   * Which of [names] the comment starts with, if any. YouTube loses the space
   * after it ("@someoneI agree"), so this puts it back.
   */
  function separateMention(comment, names) {
    var text = comment.querySelector('.YtmCommentRendererText');
    var node = text && document.createTreeWalker(text, NodeFilter.SHOW_TEXT).nextNode();
    var match = node && /^[\u200b\s]*(?=@)/.exec(node.data);
    if (!match) return null;
    var rest = node.data.slice(match[0].length);
    var name = names.filter(function(n) { return n.length > 1 && rest.indexOf(n) === 0; })
      .sort(function(a, b) { return b.length - a.length; })[0];
    if (!name) return null;
    var after = rest.slice(name.length);
    if (after && !/^[\s,.:;!?]/.test(after)) node.data = match[0] + name + ' ' + after;
    return name;
  }

  function setIfChanged(element, name, value) {
    if (element.getAttribute(name) === value) return;
    if (value === null) element.removeAttribute(name); else element.setAttribute(name, value);
  }

  function applyPageStyle() {
    setRootAttribute(HOME_ATTRIBUTE, location.pathname === '/' ? homeLayout : null);
    setRootAttribute(WATCH_ATTRIBUTE, location.pathname === '/watch' ? '' : null);
    setRootAttribute(HIDE_ATTRIBUTE, hiddenElements || null);
    applyCast();
    if (!document.getElementById('mytube-page-style')) {
      var style = document.createElement('style');
      style.id = 'mytube-page-style';
      style.textContent = HOME_CSS + WATCH_CSS + COMMENTS_CSS + REPLY_CSS + HIDE_CSS + '\n' + CAST_CSS + '\n' + CARD_PRESS_CSS + '\n' + MINI_CSS;
      (document.head || document.documentElement).appendChild(style);
    }
  }

  function tick() {
    try { applyPageStyle(); } catch (e) { console.error('MyTube applyPageStyle failed', e); }
    try { applyFilter(); } catch (e) { console.error('MyTube applyFilter failed', e); }
    // First, as it tells where a reply that was just sent goes.
    try { applyReplyBox(); } catch (e) { console.error('MyTube applyReplyBox failed', e); }
    try { applyReplies(); } catch (e) { console.error('MyTube applyReplies failed', e); }
    try { applySort(); } catch (e) { console.error('MyTube applySort failed', e); }
    try { reportChapters(); } catch (e) { console.error('MyTube reportChapters failed', e); }
    try { reportPullBox(); } catch (e) { console.error('MyTube reportPullBox failed', e); }
    try { reportBottom(); } catch (e) { console.error('MyTube mini failed', e); }
    try { applyShortTitles(); } catch (e) { console.error('MyTube applyShortTitles failed', e); }
    try { reportShortPanel(); } catch (e) { console.error('MyTube reportShortPanel failed', e); }
    try { keepUnlocked(); pressUnmuteButton(); } catch (e) { console.error('MyTube pressUnmuteButton failed', e); }
    try { pauseForComments(); } catch (e) { console.error('MyTube pauseForComments failed', e); }
    try { hideAds(); } catch (e) { console.error('MyTube hideAds failed', e); }
    try { skipVideoAd(); } catch (e) { console.error('MyTube skipVideoAd failed', e); }
  }

  // The native pull-to-refresh only knows whether the *main page* is scrolled to
  // the top — it has no idea a touch actually landed inside one of YouTube's own
  // nested scrollable panels (comments, a bottom sheet, an engagement panel), so
  // without this a downward swipe meant to scroll that panel gets eaten as a
  // page refresh instead. On every touch, walk up from the touch target (through
  // shadow DOM boundaries via composedPath) looking for a scrollable ancestor
  // that isn't the page itself; if found, tell native to disable the pull gesture
  // until the next touch starts.
  function isScrollable(el) {
    if (!el || el === document.body || el === document.documentElement) return false;
    var style = window.getComputedStyle(el);
    var overflowY = style.overflowY;
    return (overflowY === 'auto' || overflowY === 'scroll') && el.scrollHeight > el.clientHeight;
  }

  function setPullToRefreshAllowed(allowed) {
    try { window.MyTubeNative.setPullToRefreshAllowed(allowed); } catch (e) {}
  }

  // On Shorts a downward swipe means "previous short", so pull-to-refresh must
  // stay off there or it steals the gesture.
  function onShortsPage() {
    return location.pathname.indexOf('/shorts') === 0;
  }

  document.addEventListener('touchstart', function(e) {
    var path = typeof e.composedPath === 'function' ? e.composedPath() : [e.target];
    var nestedScrollable = false;
    for (var i = 0; i < path.length; i++) {
      if (isScrollable(path[i])) {
        nestedScrollable = true;
        break;
      }
    }
    setPullToRefreshAllowed(!nestedScrollable && !onShortsPage());
  }, { capture: true, passive: true });

  document.addEventListener('touchend', function() {
    setPullToRefreshAllowed(!onShortsPage());
  }, { capture: true, passive: true });

  // ---------------------------------------------------------------------------
  // Tell native what's playing: it keeps the screen awake, keeps the audio going
  // in the background, and fills in the media notification.
  //
  // Media events don't bubble, so these listen in the capture phase — that still
  // reaches document, and it covers <video> elements created later.
  // ---------------------------------------------------------------------------

  // The last video heard playing. Kept through a pause, so the notification goes
  // on describing (and controlling) it rather than, say, a muted feed preview.
  var nowPlaying = null;

  function playerOf(video) {
    var player = video.closest('.html5-video-player');
    return player && player.getVideoData ? player : null;
  }

  // Previous/next in YouTube's own player controls; null if missing or disabled.
  // Matched by position since their labels follow the user's language.
  function skipButton(index) {
    if (onShortsPage()) return null;
    var button = document.querySelectorAll('.player-middle-controls-prev-next-button')[index];
    return button && button.getAttribute('aria-disabled') !== 'true' ? button : null;
  }

  function describeNowPlaying() {
    if (!nowPlaying || !nowPlaying.isConnected) return { id: '', title: '', channel: '', live: false };
    var player = playerOf(nowPlaying);
    var data = (player && player.getVideoData()) || {};
    var idInUrl = /[?&]v=([\w-]{11})|\/shorts\/([\w-]{11})/.exec(location.href) || [];
    return {
      id: data.video_id || idInUrl[1] || idInUrl[2] || '',
      title: data.title || document.title.replace(/ - YouTube$/, ''),
      channel: data.author || '',
      live: !!data.isLive || !isFinite(nowPlaying.duration)
    };
  }

  var lastDescription = '';

  function reportPlayback() {
    var playing = false;
    var audible = false;
    var videos = document.querySelectorAll('video');
    for (var i = 0; i < videos.length; i++) {
      if (videos[i].paused || videos[i].ended) continue;
      playing = true;
      if (!videos[i].muted && videos[i].volume > 0) {
        audible = true;
        nowPlaying = videos[i];
      }
    }
    var info = describeNowPlaying();
    var hasPrevious = !!skipButton(0);
    var hasNext = !!skipButton(1);
    lastDescription = [info.id, info.title, info.channel, info.live, hasPrevious, hasNext].join('|');
    try {
      window.MyTubeNative.setPlayback(
        playing, audible, String(info.id), String(info.title), String(info.channel),
        info.id ? nowPlaying.currentTime * 1000 : 0,
        info.id && !info.live ? nowPlaying.duration * 1000 : 0,
        info.id ? nowPlaying.playbackRate : 1,
        hasPrevious, hasNext
      );
    } catch (e) {}
  }
  // On 'seeking' the position is already the new one, which may take a while to load.
  ['playing', 'play', 'pause', 'ended', 'volumechange', 'seeking', 'seeked', 'ratechange', 'durationchange'].forEach(function(type) {
    document.addEventListener(type, reportPlayback, true);
  });

  // The title and the skip buttons can settle after the video has started,
  // with no media event to announce it.
  function reportIfDescriptionChanged() {
    if (!nowPlaying) return;
    var info = describeNowPlaying();
    var description = [info.id, info.title, info.channel, info.live, !!skipButton(0), !!skipButton(1)].join('|');
    if (description !== lastDescription) reportPlayback();
  }

  // ---------------------------------------------------------------------------
  // Nudge playback back on after a seek.
  //
  // Captured logs (both in and out of fullscreen — this isn't fullscreen-
  // specific) show the player consistently taking ~1.5-2.2s to call its own
  // play() again after a seek, well after the video is already fully buffered
  // (readyState 4 / canplay). That gap reads to the user as "seeking pauses
  // the video". Whatever YouTube's own code is waiting on there isn't
  // something this script can fix, so instead: remember whether the video was
  // actually playing before the seek started, and if it's still paused a
  // short moment after the seek finishes, resume it ourselves.
  // ---------------------------------------------------------------------------
  //
  // Only nudges when the video was actually playing right before the seek —
  // not when the user had it paused and just wants to move the position
  // (double-tap seeking a paused video shouldn't start it playing; seeking a
  // playing video should keep it playing). Distinguishing those two needs
  // more than "was it ever playing" (mtShouldBePlaying used to only ever be
  // set true and never cleared): a real user pause and the seek's own
  // momentary auto-pause both fire the same 'pause' event, so a 'pause' only
  // counts as a real one if it didn't happen during an active seek — observed
  // event order is 'seeking' fires first, then 'pause' shortly after, so
  // mtSeekInProgress is already true by the time that 'pause' arrives.
  var SEEK_RESUME_GRACE_MS = 150;
  var mtShouldBePlaying = false;
  var mtSeekInProgress = false;
  document.addEventListener('playing', function() { mtShouldBePlaying = true; }, true);
  document.addEventListener('ended', function() { mtShouldBePlaying = false; }, true);
  document.addEventListener('pause', function() {
    if (!mtSeekInProgress) mtShouldBePlaying = false;
  }, true);
  document.addEventListener('seeking', function() { mtSeekInProgress = true; }, true);
  document.addEventListener('seeked', function(e) {
    mtSeekInProgress = false;
    var video = e.target;
    // Not on Shorts: there the player's own scrubbing overlay can stay stuck
    // (screen stays dimmed) if we force play() in the middle of it.
    if (!video || !mtShouldBePlaying || onShortsPage()) return;
    setTimeout(function() {
      if (video.paused && !video.ended) {
        try { video.play(); } catch (err) {}
      }
    }, SEEK_RESUME_GRACE_MS);
  }, true);

  // ---------------------------------------------------------------------------
  // Where the time goes when a video starts, one line per video. The wait turned
  // out to follow 'ads': see the fast start above.
  // ---------------------------------------------------------------------------
  var lastTapAt = Math.round(performance.timeOrigin) || Date.now();
  window.addEventListener('click', function(e) {
    if (e.isTrusted) lastTapAt = Date.now();
  }, true);

  var videoStart = null;
  document.addEventListener('loadstart', function(e) {
    videoStart = { video: e.target, tap: lastTapAt, load: Date.now(), data: 0 };
  }, true);
  document.addEventListener('loadedmetadata', function(e) {
    if (videoStart && videoStart.video === e.target) videoStart.data = Date.now();
  }, true);
  document.addEventListener('playing', function(e) {
    var start = videoStart;
    if (!start || start.video !== e.target || !start.data) return;
    videoStart = null;
    try {
      var player = start.video.closest('.html5-video-player');
      var data = player && player.getVideoData ? player.getVideoData() : null;
      var response = data && playerResponses[data.video_id];
      window.MyTubeNative.logDebug('MyTube[start]' +
        ' tapToLoad=' + (start.load - start.tap) +
        ' loadToData=' + (start.data - start.load) +
        ' dataToPlaying=' + (Date.now() - start.data) +
        ' responseToData=' + (response ? start.data - response.at : '?') +
        ' ads=' + (response ? response.ads : '?') +
        ' adblock=' + adBlockEnabled +
        ' shorts=' + onShortsPage() +
        ' try=' + ((data && requestVariants[data.video_id]) || 'none') +
        ' muted=' + start.video.muted +
        ' player=' + (player ? player.className : ''));
    } catch (err) {}
  }, true);

  // Report the video's shape so native only forces landscape on entering
  // fullscreen when the video is actually landscape — a portrait video (or a
  // Short) has to stay portrait.
  function reportVideoAspect(video) {
    if (!video || !video.videoWidth || !video.videoHeight) return;
    try { window.MyTubeNative.setVideoAspect(video.videoWidth, video.videoHeight); } catch (e) {}
  }
  document.addEventListener('loadedmetadata', function(e) { reportVideoAspect(e.target); }, true);
  document.addEventListener('playing', function(e) { reportVideoAspect(e.target); }, true);
  document.addEventListener('resize', function(e) { reportVideoAspect(e.target); }, true);

  // Shared by __mytubeVideoIsPortrait and __mytubeControl below: picks
  // the video most likely to be "the one the user is watching" — prefers one
  // that's playing, then the largest.
  function findActiveVideo() {
    var videos = document.querySelectorAll('video');
    var best = null;
    for (var i = 0; i < videos.length; i++) {
      var v = videos[i];
      if (!v.videoWidth || !v.videoHeight) continue;
      if (best === null) { best = v; continue; }
      var betterState = !v.paused && best.paused;
      var worseState = v.paused && !best.paused;
      var bigger = (v.videoWidth * v.videoHeight) > (best.videoWidth * best.videoHeight);
      if (betterState || (!worseState && bigger)) best = v;
    }
    return best;
  }

  // ---------------------------------------------------------------------------
  // The mini player and the queue: see MiniPlayer.kt.
  // ---------------------------------------------------------------------------
  function videoIdIn(url) {
    return (/[?&]v=([\w-]{11})/.exec(url) || [])[1] || '';
  }

  window.__mytubeSetMini = function(state) {
    miniState = state;
    applyCast();
    // A tall player isn't always kept on screen while the page is scrolled.
    var box = playerBox();
    if (state === 'mini' && box && box.top < 0) window.scrollTo(0, 0);
    reportPullBox();
  };
  window.__mytubeSetQueue = function(ids) {
    queuedIds = ids.split(' ').filter(Boolean);
  };

  function playerBox() {
    // The second is the place kept for the first, which is empty while it loads.
    var players = document.querySelectorAll('#player-container-id, .player-placeholder');
    for (var i = 0; i < players.length; i++) {
      var box = players[i].getBoundingClientRect();
      if (box.width && box.height) return box;
    }
    return null;
  }
  // As parts of the page's width, which native knows in its own pixels.
  window.__mytubePlayerBox = function() {
    var box = location.pathname === '/watch' && playerBox();
    return box ? [box.left, box.top, box.width, box.height].map(function(n) { return n / window.innerWidth; }) : null;
  };

  // Where the bar can go: above YouTube's own at the bottom, or nowhere (-1) with a menu
  // or dialog open, which the bar would cover.
  var lastBottom = null;
  function reportBottom() {
    if (!browsing()) return;
    var tabs = document.querySelector('ytm-pivot-bar-renderer');
    var box = tabs && tabs.getBoundingClientRect();
    var bottom = box && box.height ? Math.max(0, window.innerHeight - box.top) : 0;
    var there = document.elementFromPoint(window.innerWidth / 2, window.innerHeight - bottom - 32);
    if (there && there.closest('[class*="BottomSheet"], [class*="Scrim"], ytw-scrim, bottom-sheet-container, dialog, .dialog-container, ytm-engagement-panel')) bottom = -1;
    var report = bottom < 0 ? -1 : bottom / window.innerWidth;
    if (report === lastBottom) return;
    lastBottom = report;
    try { window.MyTubeNative.setMiniBottom(report); } catch (e) {}
  }
  // A menu slides in and out without changing what's in the page.
  if (browsing()) setInterval(reportBottom, 250);

  // The video whose menu is open, if it can go in the queue: there has to be one playing.
  var menuVideo = null;
  window.addEventListener('click', function(e) {
    var button = e.target && e.target.closest && e.target.closest('button');
    // In the menu itself, or what's around it.
    if (!button || button.closest('bottom-sheet-container, ytw-scrim')) return;
    var card = button.closest('ytm-media-item, .ytLockupViewModelHost, ytm-compact-video-renderer');
    var anchor = card && card.querySelector(VIDEO_ANCHOR);
    var playing = miniState === 'browse-mini' || miniState === 'page' && location.pathname === '/watch';
    menuVideo = null;
    if (anchor && playing) {
      var title = card.querySelector('h3, h4');
      var channel = card.querySelector('ytm-badge-and-byline-renderer, .ytContentMetadataViewModelMetadataText, .YtmCompactMediaItemByline');
      menuVideo = {
        url: anchor.href,
        title: title ? title.textContent.trim() : '',
        channel: channel ? channel.textContent.split('•')[0].trim() : ''
      };
    }
    setRootAttribute(MENU_ATTRIBUTE, !menuVideo ? null : queuedIds.indexOf(videoIdIn(menuVideo.url)) >= 0 ? 'remove' : 'add');
  }, true);

  function visibleScrim() {
    return Array.prototype.filter.call(document.querySelectorAll('.ytWebScrimHiddenButton'), function(scrim) {
      return scrim.getClientRects().length && !scrim.closest('ytm-engagement-panel');
    })[0];
  }

  // What we've drawn, which for the page is only an empty part of the element it's in.
  function onDrawnTouch(e) {
    // A script's click(), as on the fullscreen button after a rotation, says it's at 0,0:
    // the corner where the arrow is.
    if (!e.isTrusted) return;
    var target = e.target;
    if (!target || !target.closest) return;
    var point = e.changedTouches ? e.changedTouches[0] : e;
    var controls = target.closest(CONTROLS);
    var action = null;
    if (controls && getComputedStyle(controls, '::before').content !== 'none') {
      var box = controls.getBoundingClientRect();
      if (point.clientX < box.left + ARROW_PX && point.clientY < box.top + ARROW_PX) {
        action = function() { window.MyTubeNative.minimize(); };
      }
    } else if (menuVideo && target.matches(MENU) && point.clientY < target.getBoundingClientRect().top + MENU_ROW_PX) {
      action = function() {
        window.MyTubeNative.toggleQueued(menuVideo.url, menuVideo.title, menuVideo.channel);
        var scrim = visibleScrim();
        if (scrim) scrim.click();
      };
    }
    if (!action) return;
    e.stopImmediatePropagation();
    if (e.type !== 'click') return;
    e.preventDefault();
    try { action(); } catch (err) {}
  }
  ['touchstart', 'touchend', 'pointerdown', 'pointerup', 'mousedown', 'mouseup', 'click'].forEach(function(type) {
    window.addEventListener(type, onDrawnTouch, { capture: true, passive: type !== 'click' });
  });

  // Share copies the video's link, without YouTube's menu or what it adds to track where
  // the link goes. By the label, which is all that tells the button apart.
  var SHARE_LABEL = /^\s*(share|\u03ba\u03bf\u03b9\u03bd\u03bf\u03c0\u03bf\u03af|\u03ba\u03bf\u03b9\u03bd\u03ae \u03c7\u03c1\u03ae\u03c3\u03b7)/i;
  var SHARE_BARS = 'yt-compactify-video-action-bar-view-model, ytm-slim-video-action-bar-renderer, reel-action-bar-view-model';
  var SHEET = 'bottom-sheet-container';
  var SHEET_ROW = 'ytm-menu-service-item-renderer, ytm-menu-navigation-item-renderer, ytm-menu-item, yt-list-item-view-model';
  // The video of the card whose menu was opened last.
  var cardAddress = '';

  function linkTo(address) {
    var short = /\/shorts\/([\w-]{11})/.exec(address);
    if (short) return 'https://youtube.com/shorts/' + short[1];
    var id = videoIdIn(address);
    return id ? 'https://youtu.be/' + id : '';
  }

  window.addEventListener('click', function(e) {
    var target = e.target;
    if (!target || !target.closest) return;
    var address = '';
    var row = target.closest(SHEET) && target.closest(SHEET_ROW);
    if (row) {
      if (SHARE_LABEL.test(row.textContent)) address = cardAddress;
    } else {
      var button = target.closest('button');
      if (!button) return;
      if (button.closest(SHARE_BARS)) {
        if (SHARE_LABEL.test(button.getAttribute('aria-label') || '')) address = location.href;
      } else if (!button.closest(SHEET + ', ytw-scrim')) {
        var card = button.closest('ytm-media-item, .ytLockupViewModelHost, ytm-compact-video-renderer, ytm-shorts-lockup-view-model');
        var anchor = card && card.querySelector('a[href*="/watch?"], a[href*="/shorts/"]');
        cardAddress = anchor ? anchor.href : '';
      }
    }
    var link = linkTo(address);
    // Left to YouTube if it can't be copied.
    try { if (!link || window.MyTubeNative.copyLink(link) !== true) return; } catch (err) { return; }
    e.preventDefault();
    e.stopImmediatePropagation();
    if (row) {
      var scrim = visibleScrim();
      if (scrim) scrim.click();
    }
  }, true);

  // Android's back on a video's page: first what's open over it, then the mini player.
  function closeOnWatch() {
    var reply = findReplyInput();
    var panel = document.querySelector('body[engagement-panel-open] ytm-engagement-panel');
    var close = reply ? reply.closest('dialog').querySelector('.ytSpecDialogLayoutFooter button') : visibleScrim();
    if (!close && panel && panel.getClientRects().length) close = panel.querySelector('.close-button button, .ytWebScrimHiddenButton');
    if (close) close.click();
    return !!close;
  }

  // The page behind the mini player has no player: its videos open in the one that has.
  window.addEventListener('click', function(e) {
    if (!browsing()) return;
    var anchor = e.target && e.target.closest && e.target.closest('a[href]');
    if (!anchor || !/^\/(watch$|shorts\/)/.test(anchor.pathname)) return;
    var button = e.target.closest('button');
    if (button && anchor.contains(button)) return;
    e.stopImmediatePropagation();
    e.preventDefault();
    try { window.MyTubeNative.openVideo(anchor.href); } catch (err) {}
  }, true);

  // The queue goes before whatever YouTube has next, by itself or with its button.
  document.addEventListener('ended', function(e) {
    var player = playerOf(e.target);
    if (!queuedIds.length || location.pathname !== '/watch' || !player || player.classList.contains('ad-showing')) return;
    try { window.MyTubeNative.playNextInQueue(); } catch (err) {}
  }, true);
  window.addEventListener('click', function(e) {
    var button = queuedIds.length && e.isTrusted && e.target.closest && e.target.closest('.player-middle-controls-prev-next-button');
    if (!button || button !== document.querySelectorAll('.player-middle-controls-prev-next-button')[1]) return;
    e.stopImmediatePropagation();
    e.preventDefault();
    try { window.MyTubeNative.playNextInQueue(); } catch (err) {}
  }, true);

  // Where a finger can pull the video down, for native, which has to know beforehand: asked
  // when the finger is already moving, a page busy with a video answers after the pull to
  // refresh has begun. Not with something open over it.
  var sentPullBox = '';
  function reportPullBox() {
    if (miniState !== 'page' && miniState !== 'mini') return;
    var free = miniState === 'page' && !document.fullscreenElement && window.innerHeight > window.innerWidth &&
      !visibleScrim() && !document.querySelector('dialog[open]');
    var box = JSON.stringify(free && window.__mytubePlayerBox() || []);
    if (box === sentPullBox) return;
    sentPullBox = box;
    try { window.MyTubeNative.setPullBox(box); } catch (e) {}
  }
  ['scroll', 'resize', 'fullscreenchange', 'touchend'].forEach(function(type) {
    window.addEventListener(type, reportPullBox, { capture: true, passive: true });
  });

  // YouTube's own button for the chapters, next to the time. In fullscreen, sideways, it opens
  // our column instead of the page's panel: see FullscreenPanel.kt.
  window.addEventListener('click', function(e) {
    if (!e.target || !e.target.closest || !e.target.closest('.ytwPlayerTimeDisplayPlayerBarButton')) return;
    if (!document.fullscreenElement || window.innerWidth <= window.innerHeight || sentChapters === '[]') return;
    e.stopImmediatePropagation();
    e.preventDefault();
    try { window.MyTubeNative.toggleChapters(); } catch (err) {}
  }, true);

  var sentChapters = '[]';
  var sentPicture = '|';
  var controls = null;
  var controlsShown = false;
  function reportControls() {
    var shown = !!controls && controls.isConnected && controls.classList.contains('fadein');
    if (shown === controlsShown) return;
    controlsShown = shown;
    try { window.MyTubeNative.setControlsShown(shown); } catch (e) {}
  }
  var controlsObserver = new MutationObserver(reportControls);
  function reportChapters() {
    if (miniState !== 'page' && miniState !== 'mini') return;
    var id = location.pathname === '/watch' ? videoIdIn(location.search) : '';
    // The first video's are in the page itself, which none of our patches sees.
    if (id && !chapters[id] && window.ytInitialData && typeof window.ytInitialData === 'object') keepChapters(window.ytInitialData);
    var json = id && chapters[id] || '[]';
    if (json !== sentChapters) {
      sentChapters = json;
      try { window.MyTubeNative.setChapters(json); } catch (e) {}
    }
    var picture = id && channelPictures[id] || '';
    var channel = id && channelIds[id] ? 'https://m.youtube.com/channel/' + channelIds[id] : '';
    if (picture + '|' + channel !== sentPicture) {
      sentPicture = picture + '|' + channel;
      try { window.MyTubeNative.setChannel(channel, picture); } catch (e) {}
    }
    var now = document.querySelector(CONTROLS);
    if (now !== controls) {
      controls = now;
      controlsObserver.disconnect();
      if (now) controlsObserver.observe(now, { attributes: true, attributeFilter: ['class'] });
    }
    reportControls();
  }

  // Queried by native right after fullscreen starts, to confirm the reported
  // shape belonged to the video actually being watched.
  window.__mytubeVideoIsPortrait = function() {
    var best = findActiveVideo();
    if (!best) return null;
    return best.videoHeight > best.videoWidth;
  };

  // Called by native for the media notification, the lock screen and headset
  // buttons; the commands are listed in PlaybackControl.kt.
  // YouTube's time and progress bar follow 'timeupdate', which the video doesn't send while
  // it loads what's at the new position. So until then they'd show the old one.
  function showNewPosition(video) {
    [0, 100, 300, 700].forEach(function(delay) {
      setTimeout(function() {
        if (delay && !video.seeking) return;
        try { video.dispatchEvent(new Event('timeupdate')); } catch (e) {}
      }, delay);
    });
  }

  window.__mytubeControl = function(command, value) {
    var video = nowPlaying && nowPlaying.isConnected ? nowPlaying : findActiveVideo();
    if (!video) return;
    var button = null;
    if (command === 'play') {
      shortHold = null;
      var started = video.play();
      if (started) started.catch(function() {});
    } else if (command === 'pause') {
      video.pause();
    } else if (command === 'previous') {
      button = skipButton(0);
    } else if (command === 'next') {
      button = skipButton(1);
    } else if (command === 'seekTo' || command === 'seekBy') {
      var target = value / 1000 + (command === 'seekBy' ? video.currentTime : 0);
      target = Math.max(0, isFinite(video.duration) ? Math.min(target, video.duration) : target);
      // The player fetches what it needs for the new position; setting
      // currentTime behind its back is only the fallback.
      var player = playerOf(video);
      if (player && player.seekTo) player.seekTo(target, true);
      else video.currentTime = target;
      showNewPosition(video);
    }
    if (button) button.click();
  };

  // ---------------------------------------------------------------------------
  // Real fullscreen on rotation.
  //
  // requestFullscreen() is refused without user activation, and a script
  // click() doesn't carry any — but a click() made *while handling a real touch*
  // does. So native polls __mytubeArmFullscreen() after a rotation and, once it
  // answers 'armed', sends one real touch to the WebView. The listeners below
  // swallow that touch before YouTube sees it (so it can't pause the video or
  // toggle the controls) and press YouTube's own fullscreen button from inside
  // it. Where the touch lands is irrelevant, which is the point: the earlier
  // version aimed at the button using its portrait position and hit the video.
  //
  // Registered here, at document start, so they run ahead of YouTube's own.
  // ---------------------------------------------------------------------------
  var FULLSCREEN_BUTTON_SELECTOR = 'button.fullscreen-icon';
  var ARM_WINDOW_MS = 1000;
  var fullscreenArmedUntil = 0;

  function onTouchWhileArmed(e) {
    if (Date.now() > fullscreenArmedUntil) return;
    e.stopImmediatePropagation();
    if (e.type !== 'touchend') return;
    e.preventDefault();
    fullscreenArmedUntil = 0;
    var button = document.querySelector(FULLSCREEN_BUTTON_SELECTOR);
    if (button && !document.fullscreenElement) button.click();
  }
  ['touchstart', 'touchend', 'pointerdown', 'pointerup', 'mousedown', 'mouseup', 'click'].forEach(function(type) {
    window.addEventListener(type, onTouchWhileArmed, { capture: true, passive: type !== 'touchend' });
  });

  var IN_BETWEEN_MAX_MS = 1500;
  var inBetweenSince = 0;
  var waitingFor = '';
  function waitFor(what) {
    if (waitingFor !== what) {
      waitingFor = what;
      try { window.MyTubeNative.logDebug('MyTube[rotate] waiting for ' + what); } catch (e) {}
    }
    return 'wait';
  }

  // 'skip': nothing to do here, for now. 'wait': not ready yet, ask again. 'armed': send
  // the touch now.
  window.__mytubeArmFullscreen = function() {
    if (location.pathname !== '/watch') return 'skip';
    // Only asked when it isn't in fullscreen, so this is the page still entering or
    // leaving it, or, if it lasts, thinking that it's there.
    if (!document.fullscreenElement) inBetweenSince = 0;
    else {
      inBetweenSince = inBetweenSince || Date.now();
      if (Date.now() - inBetweenSince > IN_BETWEEN_MAX_MS) {
        inBetweenSince = 0;
        document.exitFullscreen().catch(function() {});
      }
      return waitFor('leaving');
    }
    var video = findActiveVideo();
    if (!video) return waitFor('video');
    // A square one does go fullscreen: sideways, the page cuts off its bottom.
    if (video.videoHeight > video.videoWidth) return 'skip';
    if (!document.querySelector(FULLSCREEN_BUTTON_SELECTOR)) return waitFor('button');
    waitingFor = '';
    fullscreenArmedUntil = Date.now() + ARM_WINDOW_MS;
    return 'armed';
  };

  // Whether the video has taken up the screen, sideways.
  window.__mytubeFullscreenReady = function() {
    if (!document.fullscreenElement || window.innerWidth <= window.innerHeight) return false;
    var video = findActiveVideo();
    if (!video) return false;
    var box = video.getBoundingClientRect();
    return box.width >= window.innerWidth - 2 || box.height >= window.innerHeight - 2;
  };

  // Called by native when entering or leaving "auto-landscape", the fallback for
  // when real fullscreen didn't engage after a rotation. Hiding the system bars
  // alone leaves YouTube's own page header
  // (logo/search/menu) visible, since nothing about the page itself changes.
  // Confirmed real selectors from a captured watch-page .mht:
  // ytm-mobile-topbar-renderer#header-bar plus its background layer.
  //
  // (v1.8.3 also tried force-filling #player-container-id/#player/
  // #movie_player to 100vw/100vh via position:fixed so the video would use
  // the whole landscape width — reverted: it turned the whole screen black
  // instead, most likely an opaque wrapper getting raised over the actual
  // video. Only the header hide stays.)
  (function() {
    var STYLE_ID = 'mytube-auto-landscape-style';
    function ensureStyle() {
      if (document.getElementById(STYLE_ID)) return;
      var style = document.createElement('style');
      style.id = STYLE_ID;
      style.textContent =
        'html.mytube-auto-landscape #header-bar,' +
        'html.mytube-auto-landscape .mobile-topbar-header-background' +
        '{ display: none !important; }';
      (document.head || document.documentElement).appendChild(style);
    }
    window.__mytubeSetAutoLandscapeActive = function(active) {
      try {
        ensureStyle();
        document.documentElement.classList.toggle('mytube-auto-landscape', !!active);
      } catch (e) {}
    };
  })();

  // At most once per frame: a loading page changes the DOM hundreds of times, and
  // each tick scans all of it. Running in the frame itself, rather than on a
  // timer, keeps hidden items from flashing on screen first.
  var tickScheduled = false;
  var observer = new MutationObserver(function() {
    if (tickScheduled) return;
    tickScheduled = true;
    requestAnimationFrame(function() {
      tickScheduled = false;
      tick();
    });
  });
  function startObserving() {
    if (document.body) {
      observer.observe(document.body, { childList: true, subtree: true });
      tick();
    } else {
      requestAnimationFrame(startObserving);
    }
  }
  startObserving();

  document.addEventListener('yt-navigate-finish', tick);
  setInterval(function() {
    tick();
    reportIfDescriptionChanged();
  }, 1500);

  window.__mytubeApplyFilter = function() {
    readPreferences();
    applyPageStyle();
    applyFilter();
    applyReplies();
  };
})();
"""
}
