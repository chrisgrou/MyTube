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

    const val SCRIPT = """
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
  function readPreferences() {
    try { hideEnabled = window.MyTubeNative.isHideImagePostsEnabled(); } catch (e) {}
    try { adBlockEnabled = window.MyTubeNative.isAdBlockEnabled(); } catch (e) {}
    try { homeLayout = window.MyTubeNative.getHomeLayout(); } catch (e) {}
    try { hiddenElements = window.MyTubeNative.getHiddenElements(); } catch (e) {}
    try { fastStartEnabled = window.MyTubeNative.isFastStartEnabled(); } catch (e) {}
    try { threadedReplies = window.MyTubeNative.isThreadedRepliesEnabled(); } catch (e) {}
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

  function handleResponse(obj) {
    if (!obj || typeof obj !== 'object') return obj;
    if (Array.isArray(obj)) {
      // get_watch answers with a list: [{ playerResponse: ... }, ...]
      for (var i = 0; i < obj.length && i < 10; i++) {
        if (obj[i] && obj[i].playerResponse) handleResponse(obj[i].playerResponse);
      }
      return obj;
    }
    if (obj.playabilityStatus) checkPlayability(obj);
    if (obj.onResponseReceivedEndpoints) readComments(obj.onResponseReceivedEndpoints);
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
      return origJson.apply(this, arguments).then(handleResponse);
    };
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
      videoEl.muted = !!muted;
      videoEl.setAttribute('data-mytube-volume-applied', '1');
    } catch (e) {}
  }

  // Not when it's the page that changed it: a video that starts muted by itself
  // would otherwise leave all the next ones muted too.
  var USER_CHANGE_WITHIN_MS = 1000;
  var lastLoadAt = 0;
  var lastTouchAt = 0;
  window.addEventListener('pointerdown', function(e) {
    if (e.isTrusted) lastTouchAt = Date.now();
  }, true);
  document.addEventListener('loadstart', function(e) {
    lastLoadAt = Date.now();
    e.target.removeAttribute('data-mytube-volume-applied');
  }, true);

  function savePreferredVolume(videoEl) {
    if (!isBeingWatched(videoEl)) return;
    if (lastTouchAt < lastLoadAt || Date.now() - lastTouchAt > USER_CHANGE_WITHIN_MS) return;
    try { window.MyTubeNative.setPreferredVolume(videoEl.volume, videoEl.muted); } catch (e) {}
  }

  document.addEventListener('loadedmetadata', function(e) { applyPreferredVolume(e.target); }, true);
  document.addEventListener('volumechange', function(e) { savePreferredVolume(e.target); }, true);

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
      part + 'Text { font-size: 15px; line-height: 21px; margin: 0 0 4px; }',
      part + 'Icons { width: 52px; justify-content: flex-start; }',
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
          channel.click();
          taken = true;
        }
      }
      if (!taken && target.closest('ytm-comment-renderer')) commentPressed = target.closest('ytm-comment-renderer');
      if (target.closest('.YtmCommentSimpleboxRendererHost')) commentPressed = null;
    } catch (e) {}
    if (!taken) return;
    event.preventDefault();
    event.stopImmediatePropagation();
  }, true);

  function setRootAttribute(name, value) {
    setIfChanged(document.documentElement, name, value);
  }

  // ---------------------------------------------------------------------------
  // Replies. YouTube lists them all in a row by date. One that answers another
  // starts with its author's name, so it can go under the last thing that author
  // wrote before it. Without a name it takes what the desktop page is told, below;
  // if that isn't known it stays at the first level, since YouTube only sends the
  // mobile page how many answers a reply has, and a wrong guess is worse than none.
  // ---------------------------------------------------------------------------
  function applyReplies() {
    var lists = document.querySelectorAll('ytm-comment-replies-renderer');
    for (var i = 0; i < lists.length; i++) arrangeReplies(lists[i]);
  }

  // ---------------------------------------------------------------------------
  // Who a reply is for, when it doesn't start with a name. YouTube doesn't tell the
  // mobile page, but it does tell its desktop page, for accounts that have replies
  // under replies. So when replies load, the same ones are asked for once more the
  // way the desktop page does, signed in as the page is. Agreed with the user, since
  // it uses their account; it only reads. If anything goes wrong, the names in the
  // text are what is left.
  // ---------------------------------------------------------------------------
  var MAX_REQUESTS_AT_ONCE = 4;
  var MAX_COMMENT_PAGES = 4;
  var replyIds = {};       // replyKey(author, text) -> comment id
  var replyParents = {};   // comment id -> id of the comment it answers
  var replyPages = {};     // id of a top comment -> { queue, seen, busy } of pages to ask for
  var desktopComments = null; // { videoId, token of the next page, pages, threads by id }
  var desktopFailures = 0;

  function replyKey(author, text) {
    // The app puts a space back after a name, and YouTube has invisible ones.
    return author.trim() + '|' + text.replace(/[\s\u200b-\u200f\ufeff]+/g, '').slice(0, 60);
  }

  function runsText(text) {
    return ((text || {}).runs || []).map(function(run) { return run.text || ''; }).join('');
  }

  // The mobile page doesn't show the ids, only gets them.
  function readComments(endpoints) {
    try {
      endpoints.forEach(function(endpoint) {
        var action = endpoint.appendContinuationItemsAction || endpoint.reloadContinuationItemsCommand || {};
        var under = null;
        (action.continuationItems || []).forEach(function(item) {
          var reply = item.commentRenderer;
          if (reply && reply.commentId && reply.commentId.indexOf('.') > 0) {
            replyIds[replyKey(runsText(reply.authorText), runsText(reply.contentText))] = reply.commentId;
            under = reply.commentId.split('.')[0];
          }
        });
        if (under) askDesktop(under);
      });
    } catch (e) {}
  }

  function findToken(value) {
    if (!value || typeof value !== 'object') return null;
    if (value.continuationCommand && value.continuationCommand.token) return value.continuationCommand.token;
    for (var key in value) {
      var token = findToken(value[key]);
      if (token) return token;
    }
    return null;
  }

  function askDesktop(topId) {
    if (!threadedReplies || desktopFailures > 1 || !signInCookie()) return;
    var pages = replyPages[topId] = replyPages[topId] || { queue: null, seen: {}, busy: false };
    if (pages.busy) return;
    pages.busy = true;
    var left = MAX_REQUESTS_AT_ONCE;
    function next() {
      var page = pages.queue.shift();
      if (!page) return;
      if (pages.seen[page.token]) return next();
      if (left-- <= 0) {
        pages.queue.unshift(page);
        return;
      }
      pages.seen[page.token] = true;
      return requestAsDesktop({ continuation: page.token }).then(function(response) {
        logThread('replies', readDesktopReplies(response.onResponseReceivedEndpoints, page.parent, pages), response);
        applyReplies();
        return next();
      });
    }
    var ready = pages.queue ? Promise.resolve() : findDesktopThread(topId).then(function(thread) {
      pages.queue = [];
      if (thread) logThread('thread', readDesktopReplies(thread.replies, topId, pages));
    });
    ready.then(next).catch(function(e) {
      desktopFailures++;
      logThread('failed', String(e && e.message || e).slice(0, 100));
    }).then(function() { pages.busy = false; });
  }

  function logThread(what, found, response) {
    try {
      var signedIn = response && /"key":"logged_in","value":"(\d)"/.exec(origStringify(response.responseContext || {}));
      window.MyTubeNative.logDebug('MyTube[thread] ' + what + ' ' + origStringify(found) + (signedIn ? ' signedIn=' + signedIn[1] : ''));
    } catch (e) {}
  }

  /**
   * A comment as the desktop page gets it. Only what hangs from it leads to replies
   * under replies: with what the mobile page has for its replies, even the desktop
   * page is told of them all in a row.
   */
  function findDesktopThread(topId) {
    var videoId = new URLSearchParams(location.search).get('v') || (/^\/shorts\/([\w-]+)/.exec(location.pathname) || [])[1];
    if (!videoId) return Promise.resolve(null);
    if (!desktopComments || desktopComments.videoId !== videoId) {
      desktopComments = { videoId: videoId, token: null, pages: 0, threads: {} };
    }
    var comments = desktopComments;
    function look() {
      if (comments.threads[topId]) return comments.threads[topId];
      if (comments.pages && !comments.token || comments.pages >= MAX_COMMENT_PAGES) {
        logThread('not found', { pages: comments.pages, threads: Object.keys(comments.threads).length });
        return null;
      }
      var first = comments.token ? Promise.resolve() : requestAsDesktop({ videoId: videoId }).then(function(response) {
        comments.token = findToken(findSection(response));
        if (!comments.token) throw new Error('no comments section');
      });
      return first.then(function() { return requestAsDesktop({ continuation: comments.token }); }).then(function(response) {
        comments.pages++;
        comments.token = null;
        (response.onResponseReceivedEndpoints || []).forEach(function(endpoint) {
          var action = endpoint.appendContinuationItemsAction || endpoint.reloadContinuationItemsCommand || {};
          (action.continuationItems || []).forEach(function(item) {
            var thread = item.commentThreadRenderer;
            if (thread) comments.threads[commentIdIn(thread.commentViewModel || thread.comment)] = thread;
            if (item.continuationItemRenderer) comments.token = findToken(item);
          });
        });
        logThread('comments', Object.keys(comments.threads).length, response);
        return look();
      });
    }
    return Promise.resolve(look());
  }

  function findSection(value) {
    if (!value || typeof value !== 'object') return null;
    if (value.sectionIdentifier === 'comment-item-section') return value;
    for (var key in value) {
      var section = findSection(value[key]);
      if (section) return section;
    }
    return null;
  }

  function commentIdIn(value) {
    if (!value || typeof value !== 'object') return null;
    if (typeof value.commentId === 'string') return value.commentId;
    for (var key in value) {
      var id = commentIdIn(value[key]);
      if (id) return id;
    }
    return null;
  }

  function signInCookie() {
    var match = /(?:^|; )(?:SAPISID|__Secure-3PAPISID)=([^;]+)/.exec(document.cookie);
    return match && match[1];
  }

  function requestAsDesktop(what) {
    var config = function(name) { return window.ytcfg && window.ytcfg.get ? window.ytcfg.get(name) : undefined; };
    var client = (config('INNERTUBE_CONTEXT') || {}).client || {};
    var version = config('INNERTUBE_CLIENT_VERSION') || client.clientVersion;
    var now = Math.floor(Date.now() / 1000);
    var secret = new TextEncoder().encode(now + ' ' + signInCookie() + ' ' + location.origin);
    return crypto.subtle.digest('SHA-1', secret).then(function(hash) {
      var hex = Array.from(new Uint8Array(hash)).map(function(b) { return ('0' + b.toString(16)).slice(-2); }).join('');
      var headers = {
        'Content-Type': 'application/json',
        'Authorization': 'SAPISIDHASH ' + now + '_' + hex,
        'X-Origin': location.origin,
        'X-Youtube-Client-Name': '1',
        'X-Youtube-Client-Version': version,
        'X-Goog-AuthUser': String(config('SESSION_INDEX') || 0)
      };
      if (config('DELEGATED_SESSION_ID')) headers['X-Goog-PageId'] = config('DELEGATED_SESSION_ID');
      return fetch('/youtubei/v1/next?prettyPrint=false', {
        method: 'POST',
        credentials: 'same-origin',
        headers: headers,
        body: origStringify(Object.assign({
          context: { client: {
            clientName: 'WEB',
            clientVersion: version,
            platform: 'DESKTOP',
            hl: client.hl, gl: client.gl, visitorData: client.visitorData
          } }
        }, what))
      });
    }).then(function(response) {
      if (!response.ok) throw new Error('http ' + response.status);
      return response.text();
    }).then(function(text) { return origParse.call(JSON, text); });
  }

  /** Notes who each reply is for, and the pages that are still to be asked for. */
  function readDesktopReplies(replies, parent, pages) {
    var found = { replies: 0, nested: 0, more: 0, keys: '' };
    function note(id, under) {
      if (!id || id === under) return;
      found.replies++;
      if (under.indexOf('.') > 0) found.nested++;
      replyParents[id] = under;
    }
    (function walk(value, under) {
      if (!value || typeof value !== 'object') return;
      if (value.commentThreadRenderer) {
        var thread = value.commentThreadRenderer;
        var id = commentIdIn(thread.commentViewModel || thread.comment);
        note(id, under);
        if (!found.keys && thread.replies) found.keys = Object.keys(thread).join() + ';' + Object.keys(thread.replies.commentRepliesRenderer || thread.replies).join();
        walk(thread.replies, id || under);
      } else if (value.commentViewModel || value.commentRenderer) {
        note(commentIdIn(value.commentViewModel || value.commentRenderer), under);
      } else if (value.continuationItemRenderer) {
        var token = findToken(value.continuationItemRenderer);
        if (token && !pages.seen[token]) {
          found.more++;
          pages.queue.push({ token: token, parent: under });
        }
      } else {
        for (var key in value) walk(value[key], under);
      }
    })(replies, parent);
    return found;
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
    var top = [];
    var indexById = {};
    replies.forEach(function(reply, i) {
      var name = separateMention(reply, Object.keys(lastBy));
      var parent = name ? lastBy[name] : null;
      var id = replyIds[replyKey(authorOf(reply), reply.querySelector('.YtmCommentRendererText').textContent)];
      var known = id ? indexById[replyParents[id]] : undefined;
      if (known !== undefined) parent = known;
      if (id) indexById[id] = i;
      (parent === null ? top : children[parent]).push(i);
      lastBy[authorOf(reply)] = i;
    });

    var order = 0;
    function place(indices, depth) {
      indices.forEach(function(i) {
        setIfChanged(replies[i], DEPTH_ATTRIBUTE, threadedReplies ? String(Math.min(depth, 3)) : null);
        var position = threadedReplies ? String(order++) : '';
        if (replies[i].style.order !== position) replies[i].style.order = position;
        place(children[i], depth + 1);
      });
    }
    place(top, 0);
    setIfChanged(list, THREADED_ATTRIBUTE, threadedReplies ? '' : null);
  }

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
    replyInput = input;
    setRootAttribute(REPLYING_ATTRIBUTE, input ? '' : null);
    if (!input) return;
    var footer = input.closest('dialog').querySelector('.ytSpecDialogLayoutFooter');
    if (footer && commentPressed) footer.setAttribute('data-mytube-reply-to', '\u21aa ' + authorOf(commentPressed));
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
    if (!document.getElementById('mytube-page-style')) {
      var style = document.createElement('style');
      style.id = 'mytube-page-style';
      style.textContent = HOME_CSS + WATCH_CSS + COMMENTS_CSS + REPLY_CSS + HIDE_CSS;
      (document.head || document.documentElement).appendChild(style);
    }
  }

  function tick() {
    try { applyPageStyle(); } catch (e) { console.error('MyTube applyPageStyle failed', e); }
    try { applyFilter(); } catch (e) { console.error('MyTube applyFilter failed', e); }
    try { applyReplies(); } catch (e) { console.error('MyTube applyReplies failed', e); }
    try { applyReplyBox(); } catch (e) { console.error('MyTube applyReplyBox failed', e); }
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
  ['playing', 'play', 'pause', 'ended', 'volumechange', 'seeked', 'ratechange', 'durationchange'].forEach(function(type) {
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

  // Queried by native right after fullscreen starts, to confirm the reported
  // shape belonged to the video actually being watched.
  window.__mytubeVideoIsPortrait = function() {
    var best = findActiveVideo();
    if (!best) return null;
    return best.videoHeight > best.videoWidth;
  };

  // Called by native for the media notification, the lock screen and headset
  // buttons; the commands are listed in PlaybackControl.kt.
  window.__mytubeControl = function(command, value) {
    var video = nowPlaying && nowPlaying.isConnected ? nowPlaying : findActiveVideo();
    if (!video) return;
    var button = null;
    if (command === 'play') {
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

  // 'skip': nothing to do here. 'wait': not ready yet, ask again. 'armed': send
  // the touch now.
  window.__mytubeArmFullscreen = function() {
    if (location.pathname !== '/watch' || document.fullscreenElement) return 'skip';
    if (window.innerWidth <= window.innerHeight) return 'wait';
    var video = findActiveVideo();
    if (!video) return 'wait';
    if (video.videoHeight >= video.videoWidth) return 'skip';
    if (!document.querySelector(FULLSCREEN_BUTTON_SELECTOR)) return 'wait';
    fullscreenArmedUntil = Date.now() + ARM_WINDOW_MS;
    return 'armed';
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
