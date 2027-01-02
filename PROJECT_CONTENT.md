# MyTube — Android wrapper για m.youtube.com

## Τι είναι
Native Android app (Kotlin) που είναι ένας λεπτός wrapper γύρω από `https://m.youtube.com`
μέσα σε ένα `WebView`. Δεν υπάρχει δικό μας UI γύρω από τη σελίδα (χωρίς toolbar/action bar,
edge-to-edge) — φαίνεται μόνο η σελίδα του YouTube, όπως ζητήθηκε.

Repo: `chrisgrou/mytube` (GitHub). Package/applicationId: `com.chrisgrou.mytube`.

## Γιατί υπάρχει (context)
Ο χρήστης θέλει μια εφαρμογή που:
1. Κάνει login κανονικά στο YouTube (μέσω WebView cookies — persistent storage).
2. Φιλτράρει το feed: κρύβει τα **community posts με εικόνες** (π.χ. καρουζέλ εικόνων
   από κανάλια), **χωρίς** να πειράζει τα κανονικά προτεινόμενα βίντεο ή τα Shorts.
   Ο χρήστης έχει κάνει κάτι αντίστοιχο στο project `no-algo-fb` (απόκρυψη posts στο
   Facebook feed) — ίδια λογική/φιλοσοφία εδώ.
3. Έχει ένα cog (⚙) εικονίδιο "ενσωματωμένο" στο header της σελίδας, δίπλα στο λογότυπο
   του YouTube, που ανοίγει native οθόνη ρυθμίσεων της εφαρμογής.
4. Υποστηρίζει ενημερώσεις (updates) μέσω GitHub Releases του ίδιου repo, με ιστορικό,
   παρόμοιο με το πρότυπο του project `thrylos-news`.
5. Αποκλείει διαφημίσεις, όπως κάνει ο Brave (βλ. ενότητα 5 παρακάτω).
6. Μπορεί να γίνει default handler για YouTube links (βλ. ενότητα 7 παρακάτω).
7. Επιλέγει προτιμώμενη ποιότητα βίντεο για κάθε βίντεο αυτόματα (βλ. ενότητα 8 παρακάτω).
8. Συνεχίζει να παίζει ήχο όταν κλειδώνεις την οθόνη ή αλλάζεις εφαρμογή (βλ. ενότητα 9
   και 34 παρακάτω), με play/pause από την ειδοποίηση και την οθόνη κλειδώματος.

## Αρχιτεκτονική / decisions

### 1. WebView wrapper
- `MainActivity` έχει ένα `FrameLayout` με `WebView` + `ProgressBar` (πάνω, λεπτή γραμμή
  progress κατά το loading — το μόνο "δικό μας" ορατό στοιχείο).
- Theme: `Theme.MyTube.Fullscreen` (χωρίς action bar/title, edge-to-edge, μαύρο background
  ίδιο με το dark mode του YouTube ώστε να μην φαίνεται "seam" κατά το πρώτο load).
- Cookies: `CookieManager` με `setAcceptCookie(true)` + `setAcceptThirdPartyCookies(true)`
  ώστε το login (Google account) να δουλεύει και να παραμένει μεταξύ εκκινήσεων.
- User-Agent: ορίζεται σε Chrome mobile UA string (όχι το default WebView UA) γιατί το
  YouTube μπορεί να συμπεριφέρεται διαφορετικά/να εμφανίζει προειδοποιήσεις με άγνωστο UA.
- `onShowCustomView`/`onHideCustomView` στο `WebChromeClient` για fullscreen video playback
  (χρειάζεται ώστε το play σε landscape/fullscreen να δουλεύει σωστά μέσα στο WebView).
- Config changes (rotation) δηλώνονται στο Manifest (`android:configChanges`) ώστε η
  Activity να ΜΗΝ ξαναφτιάχνεται (άρα όχι reload της σελίδας) σε περιστροφή.

### 2. Φιλτράρισμα community image posts
- Υλοποιείται 100% με **injected JavaScript** (`FeedScript.kt`), όχι server-side, αφού
  δεν ελέγχουμε το YouTube backend.
- Selectors στοχεύουν tags/classes που περιέχουν "post-renderer" (community posts), π.χ.
  `ytm-backstage-post-renderer`. Αυτά είναι **διαφορετικά** tags από τα video items
  (`ytm-rich-item-renderer` > video renderer) και τα Shorts (`ytm-reel-shelf-renderer`),
  οπότε ο φίλτρο δεν πειράζει ποτέ video/Shorts — μόνο ό,τι ταιριάζει με post-renderer.
- Toggle on/off από τις Ρυθμίσεις, αποθηκεύεται σε `SharedPreferences` (`Prefs.kt`).
  Default: **ενεργό** (κρύβει τα image posts).
- Λόγω του ότι το YouTube αλλάζει το DOM/markup του χωρίς προειδοποίηση, οι selectors
  είναι best-effort. Αν κάποια στιγμή "σταματήσει" να δουλεύει το φίλτρο, το πιθανότερο
  είναι να χρειάζεται update των selectors στο `FeedScript.kt` (function `applyFilter`).
- Η εφαρμογή τρέχει `MutationObserver` + `setInterval` (1.5s) + listener στο custom event
  `yt-navigate-finish` γιατί το m.youtube.com είναι SPA (δεν γίνεται πλήρες page load σε
  κάθε πλοήγηση μέσα στην εφαρμογή).

### 3. Πρόσβαση στις Ρυθμίσεις: native κουμπί, μέση-δεξιά της οθόνης
Ιστορικό αποτυχιών, με τη σειρά:
1. Cog "ενσωματωμένο" δίπλα στο λογότυπο του YouTube header (injected JS) — δεν
   βρισκόταν ποτέ το header markup.
2. Floating κουμπί πάνω-δεξιά (native ImageButton) — δούλευε, αλλά ο χρήστης το βρήκε
   ενοχλητικό: επικάλυπτε τα δικά του εικονίδια (search/avatar) στο header.
3. Injected "MyTube" row μέσα στη σελίδα Ρυθμίσεων του YouTube (`ytm-settings`,
   προσβάσιμη μέσω avatar → Settings) — δοκιμάστηκε **τρεις** φορές με διαφορετική
   τεχνική κάθε φορά (μέσα σε custom element `ytm-setting-generic-category`· μετά σαν
   απλό `<div>` sibling του `<ytm-settings>`· μετά `position:fixed` κολλημένο στο
   `document.body` με μέγιστο z-index) — και οι τρεις επιβεβαιώθηκαν να δουλεύουν πάνω
   σε captured DOM (.mht) απ' τον χρήστη, αλλά **καμία δεν εμφανίστηκε ποτέ στην
   πραγματική συσκευή**. Πιθανό αίτιο: το πραγματικό DOM στη συσκευή διαφέρει από αυτό
   που δείχνει ένα desktop-captured .mht (πιθανόν διαφορετικό A/B variant ή markup
   έκδοση), αλλά δεν υπήρχε τρόπος να το επιβεβαιώσουμε χωρίς live devtools access στη
   συσκευή. Ο κώδικας αφαιρέθηκε εντελώς (ήταν dead code).

**Τελική λύση**: native `ImageButton` (`buttonSettings` στο `activity_main.xml`), μικρό
(36dp) και ημιδιάφανο (`alpha=0.55`), τοποθετημένο `center_vertical|end` — στη μέση του
δεξιού άκρου της οθόνης, όχι πάνω/κάτω όπου βρίσκεται μόνιμο UI του YouTube (header,
bottom tab bar). Αυτή η θέση δεν έχει ποτέ ανταγωνιστικό στοιχείο του YouTube, οπότε δεν
"ενοχλεί" όπως η πρώτη προσπάθεια, αλλά είναι 100% αξιόπιστο επειδή δεν εξαρτάται καθόλου
από το DOM/markup της σελίδας — μόνο native Android view πάνω από το WebView.

**Εμφανίζεται μόνο στη σελίδα Ρυθμίσεων** (`m.youtube.com/select_site`, επιβεβαιωμένο URL
από captured .mht), όχι παντού — γίνεται καθαρά native, χωρίς JS: το `WebViewClient`
παρακολουθεί το URL του WebView (`onPageFinished` για πλήρες load, `doUpdateVisitedHistory`
για SPA pushState navigation — το YouTube πηγαίνει στο Settings κυρίως έτσι, όχι με πλήρες
reload) και δείχνει/κρύβει το κουμπί ανάλογα (`updateSettingsButtonVisibility` στο
`MainActivity.kt`). Καθόλου εξάρτηση από DOM αυτή τη φορά — μόνο το URL, που είναι σταθερό
και γνωστό.

### 4. Update μηχανισμός (GitHub Releases) — ίδιο pattern με `thrylos-news` / `no-algo-fb`
Αντί για semver tags, χρησιμοποιείται το ίδιο μοτίβο με τα άλλα δύο projects του χρήστη:
ένα **σταθερό tag `latest`** που το CI αντικαθιστά σε κάθε push, και ένα versionCode που
προέρχεται απευθείας από τον αριθμό build του CI.

- **`versionCode`** (στο `app/build.gradle.kts`) = `System.getenv("GITHUB_RUN_NUMBER")`
  (fallback `1` για τοπικά builds). Κάθε CI run παίρνει αυξανόμενο, μοναδικό αριθμό.
- **Committed debug keystore** (`keystore/debug.keystore`, στο repo — δεν είναι μυστικό,
  είναι σκόπιμα δημόσιο): χωρίς αυτό, κάθε CI run θα υπέγραφε το APK με νέο, τυχαίο
  debug key (αφού το CI runner δεν έχει `~/.android/debug.keystore` από πριν), και το
  Android θα αρνιόταν να κάνει "update" πάνω από την προηγούμενη εγκατάσταση (θα ζητούσε
  uninstall πρώτα, αφού θα έβλεπε διαφορετική υπογραφή). Το `debug` build type δείχνει σε
  αυτό το keystore ρητά.
- **`UpdateChecker.kt`** (`update/` package): καλεί
  `GET https://api.github.com/repos/chrisgrou/mytube/releases/tags/latest`, διαβάζει το
  πρώτο asset (το APK, ονομασμένο `mytube-<versionCode>.apk`), εξάγει το version code από
  το **όνομα του αρχείου** (regex), και το συγκρίνει με το `BuildConfig.VERSION_CODE`.
- **`UpdateInstaller.kt`**: κατεβάζει το APK σε `cacheDir/updates/` (OkHttp, με progress
  callback), το εκθέτει μέσω `FileProvider` (χρειάζεται ξανά `<provider>` στο Manifest +
  `res/xml/file_paths.xml`), και ανοίγει installer intent.
- Χρειάζεται `REQUEST_INSTALL_PACKAGES` permission· αν ο χρήστης δεν έχει επιτρέψει
  εγκατάσταση από άγνωστες πηγές, τον στέλνουμε στο `ACTION_MANAGE_UNKNOWN_APP_SOURCES`.
- **Έλεγχος μόνο χειροκίνητα** (κουμπί "Έλεγχος για ενημερώσεις" στις Ρυθμίσεις) — καμία
  background/startup κλήση, όπως αποφασίστηκε.
- **Ιστορικό**: το *τοπικό ιστορικό εγκαταστάσεων* (`Prefs.historyEntries()`) καταγράφεται
  αυτόματα από το `MyTubeApp.onCreate()` κάθε φορά που αλλάζει το version code της
  εγκατεστημένης εφαρμογής. Τα release notes του πιο πρόσφατου build (changelog από τα git
  commits) εμφανίζονται inline μετά από κάθε "Έλεγχος για ενημερώσεις".
- **CI**: ένα και μοναδικό `.github/workflows/build.yml`, ίδιο σχήμα με τα άλλα projects:
  - Τρέχει σε **κάθε push** σε οποιοδήποτε branch, σε κάθε pull request, και έχει και
    "Run workflow" κουμπί (manual trigger) στο Actions tab.
  - Χτίζει `assembleDebug` και το ανεβάζει ως **build artifact** (`mytube-debug`) — αυτό
    κατεβάζεις απευθείας από ένα run στο Actions tab, χωρίς να χρειάζεται release/tag.
  - Σε κάθε **push** (όχι σε PR), διαγράφει και ξαναδημιουργεί το prerelease `latest`
    με το APK attached και σημειώσεις από το git log του push — αυτό είναι που "βλέπει"
    ο in-app updater.

### 5. Αποκλεισμός διαφημίσεων (toggle στις Ρυθμίσεις, default ON)
Τρία επίπεδα, γιατί το YouTube σερβίρει τις διαφημίσεις με τρεις διαφορετικούς τρόπους:

1. **Network level** (`AdBlocker.kt` + `shouldInterceptRequest`): μπλοκάρει requests προς
   ad/tracker domains (doubleclick, googlesyndication, googleadservices, adservice.google.*,
   google-analytics, 2mdn κ.λπ.) και προς συγκεκριμένα ad paths του youtube.com
   (`/pagead/`, `/api/stats/ads`, `/ptracking`). Αυτή είναι η ίδια βασική ιδέα με τον Brave.
   - Η λίστα είναι **σκόπιμα συντηρητική**: `*.googlevideo.com` (τα ίδια τα streams),
     `i.ytimg.com`/`yt3.ggpht.com` (thumbnails) και όλα τα `accounts.google.com` (login)
     ΔΕΝ μπλοκάρονται ποτέ — αν μπουν στη λίστα, σπάει η αναπαραγωγή ή το login.
   - Το `shouldInterceptRequest` καλείται σε background thread για **κάθε** request, οπότε
     το preference διαβάζεται μία φορά σε ένα `@Volatile` field (refresh στο `onResume`),
     ποτέ SharedPreferences μέσα στο hot path.
2. **In-stream ads (pre-roll/mid-roll)** — δεν μπλοκάρονται με URL: το media τους έρχεται
   από τα ίδια googlevideo.com hosts με το κανονικό βίντεο, και οι οδηγίες αναπαραγωγής
   είναι μέσα στο κανονικό `/youtubei/v1/player` response. Οπότε στο `FeedScript.kt`
   αφαιρούνται τα ad fields (`adPlacements`, `playerAds`, `adSlots`,
   `adBreakHeartbeatParams`) **πριν** τα διαβάσει ο κώδικας του YouTube, με τρία patches:
   `JSON.parse` (XHR/inline), `Response.prototype.json` (fetch — είναι native και ΔΕΝ περνά
   από το JSON.parse), και ένα setter στο `window.ytInitialPlayerResponse` (το πρώτο
   response ανατίθεται ως object literal, δεν το πιάνει κανένα από τα άλλα δύο).
   - **Δουλεύει μόνο επειδή** το script τρέχει σε document-start
     (`WebViewCompat.addDocumentStartJavaScript`), πριν από κάθε script της σελίδας.
   - Fallback αν παρ' όλα αυτά παίξει διαφήμιση: auto-skip / fast-forward, αυστηρά
     gated σε ad markers (`.ad-showing` κ.λπ.) ώστε να μη γίνει ποτέ scrub κανονικό βίντεο.
3. **Display ads στο feed**: κρύβονται με γνωστά ad renderer tags ΚΑΙ με heuristic που ψάχνει
   το badge "Sponsored"/"Διαφήμιση" μέσα σε feed item και κρύβει όλο το item. Το heuristic
   υπάρχει επειδή τα ad renderer tags αλλάζουν συχνά — και επειδή σε κανένα από τα .mht
   snapshots που είχαμε δεν έτυχε να υπάρχει διαφήμιση, άρα δεν επιβεβαιώθηκαν με πραγματικό
   DOM (σε αντίθεση με τα community posts). Κάθε item σκανάρεται μία φορά
   (`data-mytube-adscan`) για να μην κοστίζει σε μεγάλο feed.

⚠️ Το YouTube δουλεύει ενεργά ενάντια στα ad blockers. Αν κάποια στιγμή εμφανιστούν ξανά
διαφημίσεις ή μήνυμα τύπου "ad blocker detected", το πιθανότερο είναι ότι άλλαξαν τα ονόματα
των πεδίων/των selectors — ζήτα ένα .mht snapshot και ενημέρωσε το `FeedScript.kt`.

### 6. Fullscreen playback
- `onShowCustomView`/`onHideCustomView`: το player view μπαίνει σε ένα `PlayerGestureLayout`
  (custom `FrameLayout`) πάνω στο decor view, κρύβονται τα system bars (immersive, με
  `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`) και η οθόνη γυρίζει ανάλογα με το **σχήμα του
  βίντεο**: `SENSOR_LANDSCAPE` για κανονικά, `SENSOR_PORTRAIT` για κάθετα/Shorts (αλλιώς
  ένα κάθετο βίντεο θα γύριζε άσκοπα στο πλάι). Στην έξοδο επανέρχονται όλα.
  - Το σχήμα το αναφέρει το injected script (`loadedmetadata`/`playing`/`resize`) και
    εφαρμόζεται αμέσως από την τελευταία τιμή ώστε να μη φαίνεται flip· αμέσως μετά γίνεται
    επιβεβαίωση με `evaluateJavascript` (`window.__mytubeVideoIsPortrait`) γιατί η
    cached τιμή μπορεί να προήλθε από άλλο video της σελίδας (π.χ. autoplay preview στο
    feed). Η επιλογή προτιμά βίντεο που παίζει, μετά το μεγαλύτερο.
  - Δουλεύει χωρίς recreation της Activity επειδή το Manifest έχει ήδη
    `configChanges="orientation|screenSize|..."`.
- **Gestures**: το `PlayerGestureLayout` κάνει intercept **μόνο** κάθετα drags πέρα από το
  touch slop (και μόνο όταν το |dy| υπερτερεί σαφώς του |dx|) — έτσι taps (play/pause,
  εμφάνιση controls) και οριζόντια drags (seek) φτάνουν κανονικά στον player από κάτω.
  Αριστερό μισό = φωτεινότητα (`window.attributes.screenBrightness`), δεξί = ένταση
  (`AudioManager`, με flag 0 ώστε να μη βγαίνει το system volume UI — δείχνουμε δικό μας).
  - Η ένταση συσσωρεύεται ως float μέσα στο gesture, γιατί το stream volume είναι πολύ
    χοντρικό (0..15) και αλλιώς μικρά drags στρογγυλοποιούνται στο τίποτα.
  - Η φωτεινότητα επιστρέφει στο system default (`BRIGHTNESS_OVERRIDE_NONE`) στην έξοδο.
  - **Bug (v1.7.2)**: το `onTouchEvent` επέστρεφε `true` χωρίς όρους για κάθε `ACTION_MOVE`
    (το `if (dragging)` καθόριζε μόνο αν θα καλούνταν το `onVerticalDrag`, όχι το `return`).
    Αν το εσωτερικό video view δεν κατανάλωνε ένα tap-event μόνο του, το event έπεφτε πίσω
    στο `onTouchEvent` του γονέα και "καταπινόταν" εκεί χωρίς λόγο — αυτό χαλούσε το timing
    ενός double-tap (π.χ. double tap για seek +10": ο χρήστης το ανέφερε ως το βίντεο να
    μπαίνει σε παύση αντί να συνεχίσει). Διορθώθηκε ώστε το layout να μην καταναλώνει τίποτα
    εκτός αν υπάρχει ήδη ενεργό κάθετο drag (`if (!dragging) return false` στην αρχή).
  - **Bug (v1.7.3, ξεχωριστό)**: μετά το παραπάνω fix, ο χρήστης ανέφερε ότι seek +10" ΚΑΙ
    χειροκίνητο σέρνιμο της μπάρας σε fullscreen δούλευαν (το seek γινόταν), αλλά το βίντεο
    έμενε σε παύση. Αιτία: το `enterFullscreen` έκανε `webView.visibility = View.GONE`. Το
    Chromium συσχετίζει την ορατότητα του View με το αν θεωρεί τη σελίδα visible/foreground
    και throttle-άρει timers/JS callbacks όταν όχι — άρα το δικό του JS logic του YouTube
    που πρέπει να τρέξει μετά το `seeked` event για να καλέσει ξανά `play()` καθυστερούσε ή
    δεν έτρεχε καθόλου. Λύση: το WebView μένει `VISIBLE` σε όλη τη διάρκεια του fullscreen —
    δεν χρειαζόταν να κρύβεται έτσι κι αλλιώς, αφού το αδιαφανές fullscreen container το
    καλύπτει πλήρως οπτικά.
  - ⚠️ **Ο χρήστης δοκίμασε αυτό το build και το πρόβλημα παρέμεινε** ("πάλι κάνει παύση") —
    άρα η θεωρία περί throttling λόγω `View.GONE` ήταν λάθος ή τουλάχιστον ανεπαρκής. Αντί
    για τρίτη μαντεψιά, προστέθηκε **προσωρινό diagnostic logging** γύρω από τα video events
    (`seeking`/`seeked`/`pause`/`play`/`playing`/`waiting`/`stalled`/`canplay`/`suspend`) στο
    `FeedScript.kt`, με timestamp + `paused`/`currentTime`/`readyState`/`networkState` του
    video element — μέσω `console.log('MyTube[seekdebug] ...')`, ήδη προωθείται σε Logcat με
    tag `MyTubeWebView` από το υπάρχον `onConsoleMessage`. **Επόμενο βήμα**: ο χρήστης να
    αναπαράγει το πρόβλημα ενώ κάποιος βλέπει/καταγράφει το logcat (π.χ. `adb logcat -s
    MyTubeWebView` από υπολογιστή, ή κάποια logcat-viewer εφαρμογή στο ίδιο το κινητό), ώστε
    να φανεί ποιο ακριβώς event λείπει/έρχεται λάθος πριν αποφασιστεί το πραγματικό fix. Να
    αφαιρεθεί το logging μόλις βρεθεί η αιτία.
  - Ο χρήστης δεν έχει τρόπο να δει Logcat στη συσκευή του — δεν υπάρχει adb/υπολογιστής
    διαθέσιμος. Λύση (v1.7.5): οι ίδιες γραμμές φτάνουν πλέον και σε ένα in-memory ring
    buffer στο native (`DebugLog.kt`, τελευταίες ~300 γραμμές), μέσω νέας JS bridge method
    `MyTubeNative.logDebug(message)`. Το `SettingsActivity` έχει μια προσωρινή ενότητα
    "Debug log" με κουμπί που αντιγράφει το buffer στο clipboard — ο χρήστης το κάνει paste
    κατευθείαν στη συνομιλία. Όλο αυτό (DebugLog.kt, το bridge method, το section στο
    settings layout) είναι προσωρινό και θα αφαιρεθεί μαζί με το υπόλοιπο diagnostic
    logging μόλις βρεθεί η πραγματική αιτία του seek-pause bug.
  - **Το debug log αποκάλυψε τα πραγματικά δεδομένα (v1.7.6)**: ο χρήστης ανέφερε ότι το
    πρόβλημα συμβαίνει **και εκτός fullscreen** — άρα καμία σχέση με `PlayerGestureLayout`
    ή με `webView.visibility` (και τα δύο μόνο σε fullscreen τρέχουν). Το log έδειξε το
    πραγματικό μοτίβο: `seeking` → `pause` (φυσιολογικό, άμεσο) → `seeked` με
    `readyState=4` (ήδη πλήρως buffered) → αλλά το `play` event από το ίδιο το YouTube
    έρχεται **σταθερά ~1.5-2.2 δευτερόλεπτα αργότερα**, όχι αμέσως. Αυτή η καθυστέρηση
    (πιθανό δικό του ad-eligibility/analytics check στο YouTube, όχι κάτι δικό μας) είναι
    αυτό που ο χρήστης αντιλαμβάνεται ως "μπαίνει σε παύση". Fix: το injected script
    θυμάται αν το βίντεο έπαιζε πριν το seek (`mtShouldBePlaying`, ενημερώνεται μόνο από
    πραγματικό `playing`/`ended`, όχι από το ενδιάμεσο `pause` του ίδιου του seek) και, αν
    μετά το `seeked` παραμένει σε παύση πάνω από 600ms, καλεί το ίδιο `video.play()`. Δεν
    διορθώνει την υποκείμενη αιτία του YouTube — απλά δεν την περιμένει.
- **Keep screen on**: ένα WebView δεν κρατάει την οθόνη ξύπνια όπως ο browser, οπότε η οθόνη
  σκοτείνιαζε στη μέση του βίντεο. Το injected script ακούει `play`/`playing`/`pause`/`ended`
  **σε capture phase** (τα media events δεν κάνουν bubble) και το native βάζει/βγάζει
  `FLAG_KEEP_SCREEN_ON`. Καλύπτει και inline και fullscreen αναπαραγωγή.
- Το back button βγάζει πρώτα από fullscreen (`leaveFullscreenIfActive`) πριν πάει σε
  `webView.goBack()` ή έξοδο από την εφαρμογή.

### 7. Default handler για YouTube links
- Intent-filter με `ACTION_VIEW` + `BROWSABLE` για τα hosts youtube.com, www.youtube.com,
  m.youtube.com, music.youtube.com, youtu.be (σχήμα ίδιο με το `no-algo-fb` για
  facebook.com links).
- **Χωρίς `android:autoVerify`**: αυτό απαιτεί ένα `assetlinks.json` αρχείο hosted στο
  `https://youtube.com/.well-known/assetlinks.json` που μόνο η ίδια η Google μπορεί να
  δημοσιεύσει — δεν μπορούμε να το κάνουμε auto-verified default. Χωρίς αυτό, το Android
  δείχνει την εφαρμογή στο "Open with" chooser όταν πατηθεί ένα YouTube link· ο χρήστης
  μπορεί να την κάνει μόνιμο default είτε επιλέγοντάς την εκεί (με "Always"), είτε από
  Ρυθμίσεις Android → Εφαρμογές → MyTube → Set as default → Add link.
- `launchMode` άλλαξε από `singleTop` σε **`singleTask`**: αν η εφαρμογή τρέχει ήδη και
  πατηθεί ένα YouTube link αλλού, θέλουμε να ξαναχρησιμοποιηθεί το ίδιο instance (όχι νέο
  πάνω από το παλιό) — το νέο URL φτάνει μέσω `onNewIntent`, όχι νέο `onCreate`.
- `onNewIntent`/`youTubeUrlFrom(intent)` στο `MainActivity.kt`: αν το intent είναι
  `ACTION_VIEW` με http(s) data URI, φορτώνεται απευθείας στο WebView (καλύπτει και cold
  start μέσω link, και ήδη-τρέχουσα εφαρμογή).

### 8. Προτιμώμενη ποιότητα βίντεο
- Το YouTube player εκθέτει το ίδιο JS API που χρησιμοποιεί και το επίσημο IFrame Player
  API (`setPlaybackQuality`/`setPlaybackQualityRange`) πάνω στο element `#movie_player`
  (class `ytp-mweb-player`) — επιβεβαιωμένο ότι υπάρχει στο πραγματικό captured DOM μιας
  σελίδας βίντεο.
- Ρύθμιση στο Settings (`buttonVideoQuality` → `AlertDialog` με single-choice list) που
  αποθηκεύει ένα από τα `VideoQuality` ids (`auto`, `hd1080`, `hd720`, `large`=480p,
  `medium`=360p, `small`=240p, `tiny`=144p — τα ίδια strings που περιμένει το YouTube API).
  Default: `auto` (δεν κάνει τίποτα, αφήνει το YouTube να διαλέξει μόνο του).
- Το injected script (`applyPreferredQuality` στο `FeedScript.kt`) καλεί
  `getPreferredVideoQuality()` από το bridge και εφαρμόζει τη ρύθμιση σε κάθε `video`
  element **μία φορά ανά βίντεο** (στο `loadedmetadata`/`playing`, με guard attribute
  `data-mytube-quality-applied` ώστε αν ο χρήστης αλλάξει χειροκίνητα την ποιότητα μέσα
  στο ίδιο βίντεο μετά, να μην το "παλέψουμε" ξανά).
- ⚠️ Δεν έχει επιβεβαιωθεί σε πραγματική συσκευή ότι το `setPlaybackQuality` πράγματι
  αλλάζει την ποιότητα στο mobile web player (το API elements υπάρχουν, αλλά δεν είδαμε
  live behavior) — αν δεν πιάσει, το επόμενο βήμα θα ήταν να ελεγχθεί
  `player.getAvailableQualityLevels()` σε πραγματική συσκευή.

### 9. Background audio (χωρίς media notification controls ακόμα)
Ζητήθηκε ρητά σε δύο βήματα από τον χρήστη: πρώτα background audio, μετά media notification
controls (ξεχωριστό, μελλοντικό task).

- **Το πρόβλημα**: ένα απλό WebView-wrapper app δεν κρατάει τον ήχο να παίζει όταν ο χρήστης
  κλειδώνει την οθόνη ή αλλάζει εφαρμογή — το Android σταματάει/σκοτώνει τη διαδικασία
  (process) του backgrounded app μετά από λίγο, ό,τι κι αν κάνει η ίδια η σελίδα/JS.
- **Η λύση**: `PlaybackService.kt`, ένα minimal foreground `Service` (`foregroundServiceType
  ="mediaPlayback"`). Ξεκινάει/σταματάει από το `MainActivity` (`setPlaybackServiceRunning`)
  μέσα στο ήδη υπάρχον `onVideoPlayingChanged` callback (το ίδιο σήμα play/pause που ήδη
  χρησιμοποιούσαμε για το `FLAG_KEEP_SCREEN_ON`).
  - Το foreground service είναι αυτό που εμποδίζει το Android να σκοτώσει τη διαδικασία —
    δεν κάνουμε τίποτα άλλο "μαγικό" στο ίδιο το WebView. Το Chromium engine που τρέχει το
    YouTube ήδη εξαιρεί (δεν throttle-άρει) tabs που παίζουν ήχο, οπότε η ίδια η αναπαραγωγή
    συνεχίζεται φυσιολογικά όσο η διαδικασία μένει ζωντανή.
  - Απαιτεί μια μόνιμη (ongoing) notification όσο τρέχει — υποχρεωτικό από το ίδιο το
    Android για foreground services, χωρίς κουμπιά προς το παρόν (θα προστεθούν με το media
    notification controls task). Tap πάνω της ανοίγει την εφαρμογή.
  - Ζητάει `POST_NOTIFICATIONS` permission μία φορά στο `onCreate` (Android 13+) — αν δεν
    δοθεί, το service συνεχίζει να τρέχει κανονικά (ο ήχος συνεχίζεται), απλά χωρίς ορατή
    notification.
  - Ζητάει audio focus (`AudioManager`, `AUDIOFOCUS_GAIN`) ώστε να συμπεριφέρεται σωστά με
    άλλες εφαρμογές ήχου (π.χ. duck/pause), αλλά δεν διαχειρίζεται ακόμα το reaction σε
    audio focus loss (θα μπει μαζί με το media session στο επόμενο task).
- ⚠️ **Δοκιμάστηκε σε πραγματική συσκευή (build #22) και ΔΕΝ δούλεψε** — ο χρήστης ανέφερε
  "δεν συνεχίζει". Αιτία (διάγνωση, βλ. ενότητα 10): το `PlaybackService` κρατάει ζωντανή τη
  διαδικασία, αλλά αυτό από μόνο του δεν αρκεί — το ίδιο το YouTube player JS σταματάει το
  βίντεο μόλις η σελίδα αναφερθεί ως "hidden" μέσω του Page Visibility API.
- Πιθανό μελλοντικό σημείο τριβής (άσχετο με το παραπάνω): aggressive battery optimization
  από κάποια OEM (Xiaomi/Huawei/κ.λπ.) μπορεί να σκοτώσει και foreground services αν δεν
  εξαιρεθεί η εφαρμογή χειροκίνητα από τον χρήστη· δεν ζητάμε "Ignore battery optimizations"
  αυτόματα (πιο invasive permission prompt).

### 10. Background audio fix — Page Visibility API suppression ("resume guard")
Μετά το build #22 ο χρήστης ανέφερε ότι ο ήχος δεν συνεχίζει στο background παρόλο που το
`PlaybackService` (ενότητα 9) κρατάει τη διαδικασία ζωντανή.

- **Η πραγματική αιτία**: το `PlaybackService` λύνει μόνο το "μην σκοτώσει το Android τη
  διαδικασία". Δεν λύνει ότι το ίδιο το web player JS του YouTube παρακολουθεί το Page
  Visibility API (`document.hidden`/`visibilitychange`) και σταματάει μόνο του το βίντεο
  μόλις η σελίδα αναφερθεί ως κρυμμένη — ίδια συμπεριφορά με σχεδόν κάθε site με video player
  (εξοικονόμηση μπαταρίας/bandwidth όταν το tab δεν είναι ορατό).
- **Η λύση**: προστέθηκε στο `FeedScript.kt` ένα "resume guard" pattern, προσαρμοσμένο από το
  ήδη αποδεδειγμένο `resume_guard.js` του project `no-algo-fb` (εκεί λύνει ανάλογο πρόβλημα).
  - `document.hidden`/`webkitHidden`/`visibilityState`/`webkitVisibilityState` γίνονται pinned
    μέσω `Object.defineProperty` ώστε να αναφέρουν πάντα "ορατό".
  - Τα events `visibilitychange`, `webkitvisibilitychange`, `pagehide`, `pageshow`, `freeze`,
    `resume` παγιδεύονται σε **capture phase πάνω στο `window`** — το DOM περνάει από εκεί
    πριν φτάσει σε οποιονδήποτε listener πάνω στο `document` (όπου πραγματικά γίνεται dispatch
    το `visibilitychange`, και όπου ζει ο listener του ίδιου του YouTube) — άρα η σειρά
    καταγραφής (registration order) δεν έχει σημασία, μόνο η σειρά διέλευσης (capture πριν
    bubble/target).
  - Επιπλέον γίνεται override το `EventTarget.prototype.addEventListener` ώστε νέες
    εγγραφές για αυτά τα events να αγνοούνται σιωπηλά — καλύπτει events που στοχεύουν
    απευθείας το `window` (εκεί ένας capturing window listener δεν προλαβαίνει να είναι
    "πριν" γιατί ΕΙΝΑΙ ο listener του window).
  - Μπαίνει αμέσως μετά το `isAdBlockEnabled()` στο injected script, πριν το τμήμα
    αφαίρεσης διαφημιών — τρέχει σε document-start, άρα πριν προλάβει να τρέξει οποιοδήποτε
    δικό του YouTube script.
- ⚠️ **Δεν έχει επιβεβαιωθεί ακόμα σε πραγματική συσκευή** — επόμενο βήμα είναι ο χρήστης να
  ξαναδοκιμάσει background audio μετά από αυτό το build.

## Περιορισμός στο περιβάλλον όπου γράφτηκε ο κώδικας
Το sandbox αυτής της συνεδρίας **δεν έχει πρόσβαση σε `dl.google.com`** (Google's Maven
repository), το proxy το μπλοκάρει σκόπιμα (403). Το Android Gradle Plugin (AGP) βρίσκεται
ΜΟΝΟ εκεί, όχι στο Maven Central — άρα **δεν μπόρεσα να κάνω πραγματικό Gradle build /
compile εδώ**. Ο κώδικας ελέγχθηκε προσεκτικά "με το μάτι" (imports, ids, τύποι),
αλλά το πρώτο πραγματικό build πρέπει να γίνει είτε:
- τοπικά σε Android Studio (έχει πλήρη πρόσβαση internet), ή
- μέσω του GitHub Actions workflow (`release.yml`) που φτιάξαμε, πατώντας ένα tag.

Αν προκύψει compile error στο πρώτο πραγματικό build, είναι πιθανότερο να είναι κάτι
μικρό (π.χ. έκδοση εξάρτησης) παρά λάθος λογικής.

## Δομή project
```
app/src/main/java/com/chrisgrou/mytube/
  MainActivity.kt          - WebView + edge-to-edge + injection hook
  SettingsActivity.kt      - Ρυθμίσεις (filter toggle, updates, ιστορικό)
  WebAppInterface.kt       - JavascriptInterface (window.MyTubeNative)
  FeedScript.kt            - injected JS (filtering + Settings menu item)
  Prefs.kt                 - SharedPreferences wrapper
  MyTubeApp.kt             - Application, καταγραφή τοπικού ιστορικού version
  update/UpdateChecker.kt  - διαβάζει το release "latest" από το GitHub API
  update/UpdateInstaller.kt - download (OkHttp) + FileProvider + install intent
keystore/debug.keystore   - committed debug key (βλ. ενότητα 4 παραπάνω)
.github/workflows/build.yml - CI: build + artifact σε κάθε push, "latest" release σε push
```

## Επόμενα βήματα / ιδέες (δεν έχουν υλοποιηθεί ακόμα)
- Πιθανή προσθήκη badge/notification όταν υπάρχει νέα έκδοση (αν ποτέ αλλάξει η απόφαση
  από "μόνο χειροκίνητα" σε αυτόματο έλεγχο).
- Πραγματικό release keystore αν χρειαστεί ποτέ πιο "σοβαρή" διανομή.

## Debugging notes (χρήσιμο για το μέλλον)
Αρκετά bugs μέχρι τώρα λύθηκαν επειδή ο χρήστης έστειλε **.mht snapshots** πραγματικών
σελίδων του m.youtube.com (File → Save page as, ή share από τον browser). Αυτά περιέχουν
το πλήρες HTML που βλέπει πραγματικά η συσκευή — πολύ πιο αξιόπιστο από το να μαντεύουμε
selectors. Αν κάτι σχετικό με DOM/selectors "σπάσει" ξανά, το πρώτο πράγμα να ζητηθεί είναι
ένα τέτοιο .mht από την οθόνη που έχει πρόβλημα.

### 11. Μικρές βελτιώσεις μετά το seek-pause fix
- Το grace period του nudge (ενότητα 10 / v1.7.6) μειώθηκε από 600ms σε 150ms κατόπιν
  αιτήματος — τα ίδια logs έδειξαν ότι το `canplay` έρχεται σχεδόν αμέσως μετά το `seeked`,
  οπότε δεν χρειαζόταν τόσο μεγάλο περιθώριο πριν το native `video.play()`.
- **Αυτόματο fullscreen σε rotation (v1.7.7)**: `MainActivity.onConfigurationChanged`
  (χρειάστηκε γιατί το manifest έχει ήδη `configChanges="orientation|..."`, άρα δεν
  ξαναδημιουργείται η Activity σε rotation) καλεί
  `window.__mytubeEnterFullscreenIfLandscapeVideo()` όταν η συσκευή γυρίσει σε landscape
  ενώ δεν είμαστε ήδη σε fullscreen (`customView == null`). Η JS function βρίσκει το
  ενεργό video (ίδιο helper `findActiveVideo()` με το `__mytubeVideoIsPortrait`), και αν
  παίζει και είναι landscape-shaped (όχι Short/κάθετο), καλεί `video.requestFullscreen()`.
  - ⚠️ **Άγνωστο αν θα δουλέψει σε πραγματική συσκευή**: το Fullscreen API κανονικά
    απαιτεί "user gesture" (transient activation) — μια περιστροφή hardware ίσως δεν
    μετράει ως τέτοιο μέσα σε ένα τρίτο-μέρους WebView (σε αντίθεση με το πραγματικό Chrome
    app, που μπορεί να έχει ειδική μεταχείριση). Αν το browser αρνηθεί το request,
    αποτυγχάνει σιωπηλά (καμία ένδειξη σφάλματος) — απλό επόμενο βήμα αν δεν δουλέψει.

### 12. Fix: "play" σταματούσε το βίντεο σχεδόν αμέσως (v1.7.8)
Άσχετο με το seek bug — νέο debug log (ίδιο μηχανισμό, ενότητα 10) το αποκάλυψε: ο χρήστης
πατούσε play ενώ το βίντεο ήταν σε παύση, το βίντεο έπαιζε για ελάχιστα ms
(`play`→`playing`→`pause` μέσα σε 30-100ms, χωρίς κανένα `seeking` ενδιάμεσα), επαναλαμβανόμενα.

- **Αιτία**: `MainActivity.setPlaybackServiceRunning(true)` καλούνταν χωρίς όρους σε **κάθε**
  `playing` event — όχι μόνο στο πρώτο για ένα βίντεο, αλλά και σε κάθε resume από παύση,
  ανάκαμψη από buffering, επανεφαρμογή ποιότητας, κ.λπ. Κάθε τέτοια κλήση ξανάτρεχε
  `startForegroundService` → `PlaybackService.onStartCommand` → `requestAudioFocus()`, που
  έφτιαχνε ένα **καινούργιο** `AudioFocusRequest` κάθε φορά. Αυτό το επαναλαμβανόμενο request
  "διέκοπτε" το ήδη κατεχόμενο audio focus του ίδιου του WebView player (που το YouTube
  video element κρατάει φυσιολογικά όσο παίζει ήχο), προκαλώντας στο Chromium loss-of-focus
  reaction — δηλαδή αυτο-παύση του video element μέσα σε λίγα ms.
- **Fix, δύο επίπεδα**:
  1. `MainActivity`: νέο flag `playbackServiceRunning` — το `setPlaybackServiceRunning` πια
     δεν καλεί `startForegroundService`/`stopService` αν η ζητούμενη κατάσταση είναι ήδη η
     τρέχουσα (no-op όταν το request είναι redundant).
  2. `PlaybackService.requestAudioFocus()`: idempotent guard, δεν ξαναζητάει focus αν
     `audioFocusRequest != null` (ήδη το κατέχει).
- Πιθανώς προϋπήρχε από το v1.7.0 (background audio) — απλά δεν είχε αναφερθεί/εντοπιστεί
  πριν αποκτήσουμε το debug-log εργαλείο.

### 13. v1.7.8 δεν αρκούσε — το service δεν έπρεπε να ζητάει δικό του audio focus καθόλου
Ο χρήστης επιβεβαίωσε ότι το πρόβλημα της ενότητας 12 επέμενε μετά το fix, με νέο log που
έδειξε καθαρά ότι συμβαίνει σε **κάθε** πραγματικό play/pause κύκλο (όχι μόνο redundant
κλήσεις — αυτές το v1.7.8 τις είχε ήδη σταματήσει). Αυτό αποκάλυψε ότι η αρχική θεωρία ήταν
ημιτελής: το πρόβλημα δεν ήταν το πλεονάζον request, ήταν η **ίδια η ύπαρξη** ενός δεύτερου,
ανεξάρτητου audio-focus holder μέσα στην ίδια εφαρμογή.

- Κάθε φορά που ο χρήστης πατάει pause, το `MainActivity.setPlaybackServiceRunning(false)`
  σταματάει το service — που στο `onDestroy` άφηνε (abandon) το focus του. Στο επόμενο play,
  το service ξεκινούσε ξανά και ζητούσε ξανά focus (`AUDIOFOCUS_GAIN`) — αυτό είναι απόλυτα
  φυσιολογική/αναμενόμενη ροή για ΕΝΑ πραγματικό play/pause, όχι bug από μόνο του. Το
  πρόβλημα ήταν ότι αυτό το request διέκοπτε το ήδη κατεχόμενο focus του ίδιου του WebView
  player (που το Chromium κρατάει μόνο του για το ενεργό `<video>`), κάνοντάς το να χάνει
  focus και να αυτο-παυσάρει.
- **Fix**: αφαιρέθηκε εντελώς η λογική audio focus (`requestAudioFocus`/`abandonAudioFocus`,
  το `AudioFocusRequest` field) από το `PlaybackService`. Ο αρχικός σκοπός της ("να κάνουν
  duck/pause άλλες εφαρμογές ήχου") ήταν προληπτικός/μη ζητημένος ρητά — και ούτως ή άλλως
  ήδη καλύπτεται από το δικό του focus handling του Chromium/WebView για το playing video,
  οπότε δεν χρειαζόταν διπλό μηχανισμό. Το service πλέον κάνει μόνο ό,τι χρειάζεται στην
  πραγματικότητα: κρατάει τη διαδικασία ζωντανή μέσω του foreground notification.
- Το guard από το v1.7.8 (δεν ξαναστέλνει service αν ήδη τρέχει στην ίδια κατάσταση)
  παραμένει — ήταν σωστό ως προστασία από redundant κλήσεις, απλά δεν ήταν η πλήρης λύση.

### 14. Fix: auto-fullscreen (rotation) έκανε tap-to-pause παντού (v1.7.10)
Ο χρήστης επιβεβαίωσε ότι το auto-fullscreen-on-rotate (ενότητα 11 / v1.7.7) **δουλεύει**
(σημαντικό: το `video.requestFullscreen()` call πέρασε, η ανησυχία για user-gesture
requirement δεν επαληθεύτηκε ως πρόβλημα σε πράξη) — αλλά με side effect: όταν το fullscreen
μπαίνει έτσι (rotation), ένα απλό tap οπουδήποτε στην οθόνη κάνει παύση· όταν μπαίνει με το
κανονικό κουμπί fullscreen του UI, δουλεύει σωστά.

- **Αιτία**: καλώντας `video.requestFullscreen()` απευθείας, μπαίνουμε σε fullscreen μόνο σε
  επίπεδο browser API — παρακάμπτεται ο δικός του κώδικας του YouTube για είσοδο σε
  fullscreen (setup του custom controls overlay, tap-to-show-controls handling, κ.λπ.).
  Χωρίς αυτό το setup, ένα tap πέφτει στην προεπιλεγμένη συμπεριφορά του browser για
  `<video>`: tap = pause.
- **Fix**: το `__mytubeEnterFullscreenIfLandscapeVideo` τώρα κάνει `click()` στο πραγματικό
  κουμπί fullscreen του YouTube player (`.ytp-fullscreen-button`/`.ytp-fullscreen-control`/
  `aria-label`/`title` περιέχει "fullscreen"/"πλήρης οθόνη"), ώστε να τρέξει ο δικός του
  click handler — ίδιο αποτέλεσμα με το να το πατήσει ο χρήστης. Fallback στο απευθείας API
  αν δεν βρεθεί κανένα matching κουμπί (καλύτερα κάτι παρά τίποτα).
- ⚠️ Το selector για το κουμπί **δεν έχει επιβεβαιωθεί** πάνω σε πραγματικό captured DOM (σε
  αντίθεση με τα περισσότερα άλλα selectors σε αυτό το αρχείο) — αν δεν πιάσει κανένα από
  αυτά, το επόμενο βήμα θα ήταν να ζητηθεί .mht/screenshot του fullscreen player UI.

### 15. Fix: auto-fullscreen σε rotation δεν ενεργοποιούνταν πάντα (v1.7.11)
Screenshot του χρήστη επιβεβαίωσε: μετά από rotation το video απλά φάρδαινε σε landscape
(YouTube's δικό του inline-responsive layout) χωρίς να μπαίνει σε πραγματικό fullscreen —
status bar, header (λογότυπο/search/menu) παρέμεναν ορατά. Ο χρήστης παρατήρησε ότι πρέπει
πρώτα να πατήσει μέσα στο βίντεο για να "πιάσει" το auto-fullscreen στο επόμενο rotation.

- **Αιτία (θεωρία)**: το `__mytubeEnterFullscreenIfLandscapeVideo` (ενότητα 14) έκανε ένα
  και μόνο `querySelector(FULLSCREEN_BUTTON_SELECTOR)` τη στιγμή του rotation. Αν το controls
  overlay του player (όπου ζει το κουμπί fullscreen) δεν έχει ακόμα φτιαχτεί στο DOM —
  πιθανόν lazy-initialized μόνο μετά από κάποιο tap/interaction πάνω στο player — το
  selector δεν έβρισκε τίποτα, έπεφτε στο fallback (`video.requestFullscreen()` απευθείας),
  το οποίο πιθανόν επίσης απέτυχε σιωπηλά (user-gesture concern, ενότητα 11). Το προηγούμενο
  tap-πρώτα του χρήστη έκανε ακριβώς αυτό το lazy setup να τρέξει νωρίτερα.
- **Fix**: το function πλέον ξαναδοκιμάζει (retry loop, `setInterval` 250ms, έως 8 φορές
  ~2s) αντί να τα παρατήσει μετά τον πρώτο έλεγχο — δίνει χρόνο στο player να φτιάξει το
  controls overlay του πριν καταφύγουμε στο λιγότερο αξιόπιστο απευθείας API fallback.
- ⚠️ Παραμένει best-effort: αν το selector του κουμπιού είναι απλά λάθος (δεν έχει
  επιβεβαιωθεί σε πραγματικό DOM ακόμα), το retry δεν θα βοηθήσει — θα χρειαστεί τελικά ένα
  captured .mht/screenshot του fullscreen player UI για να επιβεβαιωθεί το πραγματικό markup.

### 16. Seek σε παυσαρισμένο βίντεο δεν πρέπει να ξεκινάει play (v1.7.12)
Αίτημα του χρήστη: double-tap seek σε ήδη παυσαρισμένο βίντεο πρέπει να αλλάζει μόνο τη
θέση, όχι να ξεκινάει αναπαραγωγή· αν το βίντεο ήδη έπαιζε, το seek πρέπει να συνεχίσει να
παίζει μετά (η ήδη υπάρχουσα συμπεριφορά του nudge, ενότητα 6/v1.7.6).

- Το `mtShouldBePlaying` (nudge, ενότητα 6) μέχρι τώρα γινόταν `true` σε κάθε `playing` και
  **ποτέ δεν επανερχόταν σε `false`** — άρα μετά το πρώτο play ενός βίντεο, ένα seek σε
  παυσαρισμένη κατάσταση παρέμενε να "νομίζει" ότι έπρεπε να συνεχίσει να παίζει, κάνοντας
  nudge ακόμα κι όταν ο χρήστης το είχε παυσάρει επίτηδες.
- **Fix**: προστέθηκε `mtSeekInProgress` flag (true μεταξύ `seeking` και `seeked`) και ένας
  listener στο `pause` που μηδενίζει το `mtShouldBePlaying` **μόνο αν δεν είναι ήδη σε
  εξέλιξη seek** — έτσι ξεχωρίζει σωστά μια πραγματική παύση του χρήστη (κανένα `seeking`
  δεν προηγήθηκε) από την παύση που προκαλεί το ίδιο το seek εσωτερικά (πάντα προηγείται
  `seeking`, επιβεβαιωμένο από τα captured logs — `seeking` έρχεται λίγα ms πριν το `pause`).

### 17. Auto-fullscreen σε rotation ακόμα αναξιόπιστο — diagnostic logging (v1.7.13)
Δύο προσπάθειες fix (ενότητες 14, 15) δεν το διόρθωσαν πλήρως — ο χρήστης ανέφερε ξανά ότι
δεν μπαίνει σε fullscreen αυτόματα. Αντί για άλλη μαντεψιά χωρίς στοιχεία, προστέθηκε
`MyTube[fsdebug]` logging σε κάθε κλαδί του `__mytubeEnterFullscreenIfLandscapeVideo`
(κλήση, video not found, paused/ended, portrait, button found/not found, exception, resultat
του fallback API call) — ίδιο μηχανισμό (`MyTubeNative.logDebug` → `DebugLog` → κουμπί
"Αντιγραφή debug log" στις Ρυθμίσεις) με αυτό που έλυσε επιτυχώς το seek-pause bug.

Επόμενο βήμα: ο χρήστης να περιστρέψει τη συσκευή μερικές φορές (και σε επιτυχείς και σε
αποτυχημένες περιπτώσεις αν μπορεί να τις ξεχωρίσει), μετά να αντιγράψει/στείλει τις γραμμές
`fsdebug`. Αν δεν εμφανιστεί ΚΑΘΟΛΟΥ γραμμή "called", το πρόβλημα είναι στο native
(`MainActivity.onConfigurationChanged` δεν πυροδοτείται/δεν φτάνει το `evaluateJavascript`)
όχι στο JS logic.

### 18. Βρέθηκε η αιτία του auto-fullscreen fail: retry window πολύ μικρό (v1.7.14)
Το `fsdebug` log (ενότητα 17) έδωσε την απάντηση καθαρά:

- **Αποτυχημένη περίπτωση**: `play` event με `readyState=0` (μόλις ξεκίνησε να φορτώνει),
  αμέσως μετά `waiting`, μετά **8/8 "no video found"** στο retry loop (~2" συνολικά) — το
  `findActiveVideo()` απαιτεί video με έγκυρα `videoWidth`/`videoHeight`, τα οποία δεν
  υπάρχουν πριν φορτώσει το metadata. Στο ίδιο log, το πραγματικό `seeking`/`playing` δεν
  ήρθε παρά μετά από **~9.3 δευτερόλεπτα** από το αρχικό `play()` — πολύ πιο αργά απ' όσο
  περίμενε το retry loop μας (2").
- **Επιτυχημένη περίπτωση** (ίδιο log, λίγο αργότερα): το βίντεο ήταν ήδη φορτωμένο/έπαιζε
  όταν έγινε rotation — `attempt=1 clicking fullscreen button` αμέσως, καμία καθυστέρηση.
- **Fix**: `FULLSCREEN_RETRY_ATTEMPTS` από 8 σε 48 (250ms κάθε φορά) — από ~2" σε ~12"
  συνολικό παράθυρο αναμονής. Το polling παραμένει φθηνό (απλά DOM queries), οπότε δεν
  υπάρχει ουσιαστικό κόστος στο να περιμένει περισσότερο.

### 19. Auto-fullscreen: το κουμπί "βρίσκεται" αλλά μάλλον είναι λάθος στοιχείο (v1.7.15)
Νέο log από τον χρήστη (σενάριο: βίντεο ήδη φορτωμένο) έδειξε `attempt=1 clicking
fullscreen button` — το selector βρήκε κάτι και έκανε click αμέσως, ΚΑΙ ΟΜΩΣ ο χρήστης
ανέφερε ότι δεν μπήκε σε fullscreen. Αυτό σημαίνει ότι το πρόβλημα των ενοτήτων 17-18
(retry timing) ήταν πραγματικό αλλά όχι το μοναδικό — υπάρχει και δεύτερη αιτία: πιθανόν το
`FULLSCREEN_BUTTON_SELECTOR` ταιριάζει με ένα στοιχείο που **δεν είναι** το πραγματικό
mobile fullscreen toggle (π.χ. ένα κρυφό desktop-skin κουμπί με ίδιο class name, ή κάτι με
παρόμοιο aria-label που κάνει κάτι άλλο).

- **Fix (μόνο diagnostic προς το παρόν)**: όταν βρίσκεται "κουμπί", καταγράφεται πλήρης
  περιγραφή του (`tagName`, `className`, `aria-label`, `title`, αν είναι ορατό
  `offsetParent !== null`, αν είναι `disabled`), και 300ms μετά το click ελέγχεται αν το
  `document.fullscreenElement` πράγματι άλλαξε.
- Επόμενο βήμα: νέο fsdebug log από τον χρήστη σε αποτυχημένη περίπτωση θα δείξει είτε (α)
  ότι το στοιχείο που βρέθηκε δεν είναι ορατό/είναι λάθος button — οπότε το selector πρέπει
  να στενέψει/αλλάξει, είτε (β) ότι είναι σωστό αλλά το fullscreenElement παραμένει null
  μετά το click — οπότε το πρόβλημα είναι αλλού (π.χ. πραγματικά user-gesture rejection).

### 20. Η πραγματική λύση: native synthetic touch αντί για JS .click() (v1.7.16)
Το log της ενότητας 19 έδωσε την οριστική απάντηση: `attempt=1 clicking button: BUTTON
class="icon-button fullscreen-icon" aria-label="Enter full screen" title="" visible=true
disabled=false`, και 300ms μετά `fullscreenElement=null`. Το κουμπί ήταν 100% το σωστό — το
πρόβλημα ήταν το ίδιο το μηχανισμό του `.click()`.

- **Η βαθύτερη αιτία**: το Fullscreen API του browser (Chromium) απαιτεί πραγματικό "user
  activation" — μια σημαία που θέτει το browser process όταν παραδίδει ένα πραγματικό input
  event στο renderer. Ένα JS `element.click()` καλεί κανονικά τον handler του στοιχείου,
  αλλά ΔΕΝ θέτει αυτή τη σημαία, γι' αυτό η κλήση `video.requestFullscreen()` μέσα στον
  handler του YouTube απορρίπτεται σιωπηλά.
- **Η λύση**: αντί να καλούμε `.click()` στο JS, το injected script υπολογίζει το κέντρο
  του κουμπιού (`getBoundingClientRect()`, σε CSS px) και το στέλνει στο native μέσω νέου
  bridge method `MyTubeNative.tapFullscreenButton(cssX, cssY)`. Το native
  (`MainActivity.tapFullscreenButton`) μετατρέπει σε device pixels (πολλαπλασιάζοντας με το
  `density`) και στέλνει **πραγματικό** `MotionEvent` (ACTION_DOWN + ACTION_UP) μέσω
  `webView.dispatchTouchEvent(...)` — περνάει από το πραγματικό input pipeline του Android,
  άρα το Chromium το αναγνωρίζει ως γνήσιο user gesture.
- Το diagnostic logging (ενότητες 17-19) παραμένει ενεργό ώστε να επιβεβαιωθεί ότι αυτή τη
  φορά το `fullscreenElement` πράγματι αλλάζει μετά το tap.

### 21. Ούτε το synthetic touch αρκούσε — λείπει source=SOURCE_TOUCHSCREEN (v1.7.17)
Το log επιβεβαίωσε ότι το synthetic touch (ενότητα 20) έφτασε στις σωστές συντεταγμένες
(`(400,248)`, ίδιες σε κάθε κλήση — the layout is stable) αλλά ξανά `fullscreenElement=null`
300ms μετά, σε πολλαπλές δοκιμές.

- **Πιθανή αιτία**: `MotionEvent.obtain(...)` χωρίς ρητό `source` παίρνει default
  `SOURCE_UNKNOWN` (0), όχι `SOURCE_TOUCHSCREEN`. Είναι γνωστό ότι κάποια Android/Chromium
  components ελέγχουν το source ενός MotionEvent για να αποφασίσουν αν προέρχεται από
  "αξιόπιστη" φυσική είσοδο πριν επιτρέψουν ενέργειες που απαιτούν user gesture.
- **Fix**: `downEvent.source = InputDevice.SOURCE_TOUCHSCREEN` (και στο up event) πριν το
  dispatch. Προστέθηκε επίσης logging (native, απευθείας σε `DebugLog`) του αν το
  `dispatchTouchEvent` "κατανάλωσε" (consumed) τα events, ώστε αν αποτύχει ξανά να ξέρουμε
  αν έφτασε έστω κάπου μέσα στο view hierarchy.
- ⚠️ Αν ούτε αυτό αρκέσει, το επόμενο βήμα θα ήταν να δοκιμαστεί dispatch μέσω
  `window.decorView.dispatchTouchEvent(...)` (με συντεταγμένες relative στο decor view,
  προσθέτοντας το on-screen offset του WebView) αντί απευθείας στο `webView`, ώστε το event
  να περάσει από ολόκληρο το input pipeline του παραθύρου όπως θα γινόταν με πραγματικό tap.

### 22. Auto-fullscreen: disabled μετά από 8 αποτυχίες + νέα παλινδρόμηση (v1.7.18)
Ο χρήστης ανέφερε ότι, ακόμα και μετά το source=SOURCE_TOUCHSCREEN fix (ενότητα 21), το
auto-fullscreen εξακολουθεί να μην ενεργοποιείται· επιπλέον, όταν πατάει πρώτα μέσα στο
βίντεο πριν περιστρέψει, τώρα προκαλεί **επιπλέον ανεπιθύμητη παύση**. Αυτό δείχνει ότι το
synthetic touch μερικές φορές δεν πέφτει πάνω στο πραγματικό κουμπί fullscreen αλλά πάνω
στο ίδιο το βίντεο (τυχαία απόκλιση συντεταγμένων/timing), προκαλώντας ένα απλό
tap-toggle-play-pause αντί για fullscreen.

- **Απόφαση**: μετά από 8 συνολικά αποτυχημένες προσπάθειες (retry window, click στο
  πραγματικό κουμπί, native synthetic touch, source flag) και δεδομένου ότι η τελευταία
  προσπάθεια προκαλεί ενεργό πρόβλημα (όχι απλά αδράνεια), το auto-tap **απενεργοποιήθηκε**.
  Η function πλέον μόνο καταγράφει (`found button (auto-tap disabled): ...`) χωρίς να
  ενεργεί καθόλου — μηδενικός κίνδυνος side-effect, ο χρήστης πατάει μόνος του το κουμπί.
  Ο κώδικας του native synthetic-tap (`tapFullscreenButton`) παραμένει στο `MainActivity`
  σε περίπτωση που αξίζει να ξαναδοκιμαστεί με διαφορετική προσέγγιση (π.χ. dispatch μέσω
  `window.decorView` αντί απευθείας στο WebView — βλ. σημείωση ενότητας 21).

### 23. Διερεύνηση: "η εφαρμογή έκλεισε" κατά τη διάρκεια τηλεφωνικής κλήσης
Ο χρήστης ανέφερε ότι ενώ έβλεπε βίντεο σε fullscreen, δέχτηκε κλήση, και όταν τελείωσε η
κλήση η εφαρμογή είχε "κλείσει" εντελώς (όχι απλά επιστροφή σε προηγούμενη κατάσταση). Δύο
πιθανά σενάρια: (α) πραγματικό uncaught exception/crash, (β) το Android σκότωσε εντελώς τη
διαδικασία στο background λόγω μνήμης (πολύ συνηθισμένο σε Android WebView apps, ειδικά
κατά τη διάρκεια κλήσης που η ίδια η εφαρμογή τηλεφώνου χρειάζεται μνήμη) — στην περίπτωση
(β) δεν υπάρχει καν callback στον κώδικά μας, είναι αόρατο.

- **Global crash handler** (`MyTubeApp.installCrashHandler`): πιάνει οποιοδήποτε uncaught
  exception, γράφει το stack trace σε `Prefs.lastCrashInfo` (SharedPreferences — επιβιώνει
  ακόμα κι αν σκοτωθεί η ίδια η διαδικασία, σε αντίθεση με το in-memory `DebugLog`), μετά
  αφήνει τον default handler να συνεχίσει κανονικά (δεν αλλάζει τη συμπεριφορά crash, απλά
  προσθέτει durable καταγραφή). Στο επόμενο άνοιγμα της εφαρμογής
  (`surfaceLastCrashIfAny`), αν υπάρχει αποθηκευμένο crash, μπαίνει στο `DebugLog` με tag
  `MyTube[crash]` — εμφανίζεται στο ίδιο κουμπί "Αντιγραφή debug log" στις Ρυθμίσεις.
- **Debounce στο foreground service stop** (`MainActivity.setPlaybackServiceRunning`): πριν,
  κάθε πραγματική παύση σταματούσε αμέσως το `PlaybackService` — ακριβώς η στιγμή που η
  εφαρμογή πάει background (π.χ. λόγω κλήσης) είναι η πιο ευάλωτη σε τερματισμό από το
  σύστημα αν δεν υπάρχει καμία foreground προστασία. Τώρα η πραγματική διακοπή του service
  καθυστερεί ~45 δευτερόλεπτα (`Handler.postDelayed`, ακυρώνεται αν ξαναπαίξει το βίντεο
  πριν προλάβει) — αρκετό περιθώριο ώστε μια σύντομη κλήση να μην αφαιρέσει την προστασία
  ακριβώς τη στιγμή που χρειάζεται. Στο `onDestroy` η διακοπή γίνεται **αμέσως** (bypass του
  debounce), αφού εκεί η εφαρμογή πράγματι τερματίζεται.
- ⚠️ Αν το πρόβλημα ήταν σενάριο (β) (system kill χωρίς exception), το crash handler δεν θα
  δείξει τίποτα — σε αυτή την περίπτωση το debounce είναι η ουσιαστική διόρθωση. Επόμενο
  βήμα αν επιμείνει: ο χρήστης να ελέγξει το Debug log μετά το επόμενο τέτοιο περιστατικό.

### 24. Εξωτερικά links ανοίγουν σε browser, όχι μέσα στο WebView (v1.7.19)
Αίτημα του χρήστη: links μέσα στη σελίδα (περιγραφές βίντεο, community posts, σχόλια) να
ανοίγουν στον εξωτερικό browser αντί να φορτώνουν μέσα στο MyTube.

- Το `MainActivity.shouldOverrideUrlLoading` παλιότερα άφηνε **κάθε** http(s) URL να
  φορτώσει μέσα στο WebView (`return false` χωρίς έλεγχο). Τώρα ελέγχει το host του URL: αν
  ταιριάζει με `INTERNAL_LINK_HOST_SUFFIXES` (`youtube.com`, `youtu.be`, `google.com` — το
  τελευταίο καλύπτει ευρέως το login flow: `accounts.google.com`, cookie-consent redirects,
  κ.λπ., ώστε να μην "πετάει έξω" τον χρήστη στη μέση της σύνδεσης), μένει μέσα στην
  εφαρμογή (`return false`) όπως πριν· διαφορετικά ανοίγει με `Intent.ACTION_VIEW` στον
  προεπιλεγμένο browser (`return true`, άρα το WebView δεν το φορτώνει καθόλου).
- Δεν επηρεάζει resource loads (video streams από `googlevideo.com`, thumbnails, κ.λπ.) —
  αυτά περνάνε μέσα από `shouldInterceptRequest`, όχι `shouldOverrideUrlLoading` (που
  καλείται μόνο για top-level navigation, π.χ. tap σε link, redirect σελίδας).

### 25. v1.8.0 — media notification controls, remember volume, brightness fix, auto-landscape v2
Τέσσερα ξεχωριστά αιτήματα σε ένα μήνυμα: (1) media notification controls [αρχικά
αναβλημένο από το background-audio feature], (4) remember volume/mute [δική μου πρόταση,
αποδεκτή], fix στο gesture φωτεινότητας, και re-request του auto-fullscreen-on-rotate.

**1. Media notification controls** (`PlaybackService.kt`, `PlaybackControl.kt`)
- Νέο dependency `androidx.media:media:1.7.0` για `MediaSessionCompat`/
  `PlaybackStateCompat`/`androidx.media.app.NotificationCompat.MediaStyle` (προσοχή: αυτές
  οι κλάσεις ζουν ακόμα κάτω από το πακέτο `android.support.v4.media.session.*`, όχι
  `androidx.media.session.*` — ιστορική ιδιορρυθμία της βιβλιοθήκης, δεν μετονομάστηκε ποτέ
  σε jetified namespace).
- `PlaybackService` δημιουργεί `MediaSessionCompat` στο `onCreate`, με callback
  `onPlay`/`onPause` που καλεί `PlaybackControl.toggleHandler`. Η notification πλέον έχει
  ένα action (play ή pause icon ανάλογα με την κατάσταση) μέσω `MediaStyle` συνδεδεμένο στο
  session token — εμφανίζεται και στην οθόνη κλειδώματος.
- Το "πρόβλημα" της αρχιτεκτονικής: το Service δεν έχει καμία απευθείας αναφορά στο WebView
  για να κάνει πραγματικά toggle το βίντεο. Λύση: `PlaybackControl` (νέο singleton object,
  ίδιο pattern με `DebugLog`) με ένα `var toggleHandler: (() -> Unit)?` που θέτει το
  `MainActivity` στο `onCreate` (καλεί `window.__mytubeTogglePlayback()` μέσω
  `evaluateJavascript`) και καθαρίζει στο `onDestroy`.
- `FeedScript.kt`: νέα `window.__mytubeTogglePlayback` function — βρίσκει το ενεργό video
  (`findActiveVideo()`, ήδη υπήρχε) και καλεί `.play()`/`.pause()` ανάλογα. Δουλεύει χωρίς
  πρόβλημα user-gesture (σε αντίθεση με το Fullscreen API) επειδή το
  `mediaPlaybackRequiresUserGesture` είναι ήδη `false` στις ρυθμίσεις του WebView.
- `MainActivity.setPlaybackServiceRunning` ξαναδουλεύτηκε ώστε κάθε αλλαγή playing state
  (ακόμα κι όταν το service ήδη τρέχει) να στέλνει state-update intent
  (`EXTRA_PLAYING`) που ανανεώνει τη notification/media session — πριν, η παλιά "guard
  against redundant calls" λογική σταματούσε εντελώς τέτοιες επαναλήψεις (είχε νόημα τότε
  για να μην ξαναζητείται audio focus, αλλά αυτό δεν ισχύει πια αφού αφαιρέθηκε εντελώς το
  audio focus request). Ξεχωρίζει "fresh start" (πρώτη φορά, `startForegroundService`) από
  "state refresh" (ήδη τρέχει, απλό `startService`).

**4. Remember volume/mute** (`Prefs.kt`, `WebAppInterface.kt`, `FeedScript.kt`)
- `Prefs.videoVolume` (Float, default 1f) + `Prefs.videoMuted` (Boolean, default false).
- Bridge: `getPreferredVolume()`, `isPreferredMuted()`, `setPreferredVolume(volume, muted)`.
- JS: `applyPreferredVolume(videoEl)` στο `loadedmetadata` (μία φορά ανά βίντεο, guard
  attribute ίδιο pattern με το quality) διαβάζει + εφαρμόζει· `savePreferredVolume(videoEl)`
  στο `volumechange` event αποθηκεύει. Ίδιο σχήμα με το already-υπάρχον quality feature.

**Fix: gesture φωτεινότητας μόνο αύξανε (`MainActivity.kt`)**
- Η ένταση ήδη δούλευε σωστά γιατί κρατάει `pendingVolume: Float?` ως δικό της running
  state μέσα στο gesture, ποτέ δεν διαβάζει πίσω από το `AudioManager` ενδιάμεσα. Η
  φωτεινότητα αντίθετα διάβαζε κάθε φορά `window.attributes.screenBrightness` — πιθανή
  στιγμιαία "stale" τιμή (π.χ. ακριβώς μετά από rotation/relayout) θα εξηγούσε το
  αναφερόμενο σύμπτωμα ("μόνο αυξάνει, ή επιστρέφει στην αρχική τιμή"). Προστέθηκε
  `pendingBrightness: Float?`, ίδιο pattern με το `pendingVolume` — μηδενίζεται στα ίδια
  σημεία (`onDragEnd`, `exitFullscreen`).

**Auto-landscape v2: εντελώς διαφορετική τακτική (`MainActivity.onConfigurationChanged`)**
Μετά από 8 συνολικά αποτυχημένες προσπάθειες (βλ. ενότητες 11, 14, 15, 17-22) να
ενεργοποιηθεί το πραγματικό HTML5 fullscreen του YouTube μέσω rotation — το Fullscreen API
αρνιόταν σταθερά οποιοδήποτε αίτημα που δεν προερχόταν από γνήσιο, OS-level user gesture,
ανεξάρτητα από το πόσο "αληθοφανές" το κάναμε (direct API call, πραγματικό button click,
native synthetic MotionEvent με σωστό source flag) — η λειτουργία εγκαταλείπει εντελώς
αυτή την κατεύθυνση.

- **Νέα τακτική**: αντί να προσπαθούμε να πείσουμε το Chromium ότι έγινε πραγματικό
  fullscreen request, απλά κρύβουμε τα system bars (`WindowInsetsControllerCompat`, ίδιο
  API με το πραγματικό fullscreen) στο `onConfigurationChanged` όταν η συσκευή γυρίσει σε
  landscape ενώ παίζει ένα landscape-shaped video (`videoCurrentlyPlaying` νέο field,
  ενημερώνεται από το `onVideoPlayingChanged` callback) και δεν είμαστε ήδη σε πραγματικό
  fullscreen (`customView == null`). Επιστρέφουν στο portrait (`autoLandscapeActive` flag
  για να ξέρουμε αν εμείς τα κρύψαμε, όχι το πραγματικό fullscreen flow).
- Καμία εξάρτηση από τη σελίδα καθόλου — 100% native window management, μηδενικό ρίσκο του
  είδους "λάθος tap landed on video" που προκάλεσε το προηγούμενο regression.
- Το video ήδη φαρδαίνει μόνο του σε landscape (το δικό του responsive CSS του YouTube, το
  είδαμε ήδη σε screenshot του χρήστη) — αυτό το feature απλά προσθέτει το immersive chrome
  που έλειπε, όχι τα controls/overlay του πραγματικού YouTube fullscreen player.
- **Καθαρίστηκε όλος ο παλιός κώδικας** της προηγούμενης προσέγγισης: το
  `__mytubeEnterFullscreenIfLandscapeVideo` JS function (μαζί με το button-selector/retry-
  loop/fsdebug logging του), το native `tapFullscreenButton` (synthetic MotionEvent
  dispatch) και το αντίστοιχο bridge method — όλα dead code πλέον, αφαιρέθηκαν εντελώς.

### 26. Redesign Ρυθμίσεων (v1.8.1)
Ο χρήστης ανέφερε "το μενού των ρυθμίσεων είναι χάλια" με screenshot. Εντοπίστηκε η
πραγματική αιτία: `Theme.MyTube`'s `colorPrimary` είναι `@color/black` (σχεδόν μαύρο, για
την αισθητική του WebView) — ένα default γεμισμένο `MaterialButton` χρησιμοποιεί
`colorPrimary` ως φόντο, άρα ήταν μαύρο πάνω σε μαύρο, ουσιαστικά αόρατο· έμενε μόνο το
κεφαλαιοποιημένο κείμενο (default `textAllCaps` των Material buttons).

- **Fix**: νέο style `Widget.MyTube.Button` (σε `themes.xml`), βασισμένο σε
  `Widget.MaterialComponents.Button.OutlinedButton` — ορατό περίγραμμα + κείμενο σε
  `youtube_red`, `textAllCaps=false`. Εφαρμόστηκε σε όλα τα κουμπιά του Settings layout.
- **Header**: το `SettingsActivity` χρησιμοποιεί το ίδιο `NoActionBar`/`windowNoTitle` θέμα
  με το MainActivity (καμία δική του παραλλαγή), άρα δεν είχε καθόλου ορατό τίτλο ή τρόπο
  επιστροφής πέρα από το system back gesture. Προστέθηκε μια απλή header row (τίτλος +
  κουμπί πίσω, νέο `ic_arrow_back.xml` vector) πάνω από το scrollable περιεχόμενο —
  το root layout άλλαξε από ένα μόνο `NestedScrollView` σε vertical `LinearLayout`
  (header + `NestedScrollView` με `layout_weight="1"`).
- **Ιστορικό ενημερώσεων**: το `renderHistory()` εμφάνιζε ΟΛΕΣ τις εγγραφές — μεγαλώνει
  επ' άπειρον σε κάθε νέο build. Περιορίστηκε στις `HISTORY_ENTRIES_SHOWN = 6` πιο
  πρόσφατες, με μια γραμμή "+N παλαιότερες" αν υπάρχουν κι άλλες.
- ⚠️ Η ευρύτερη αιτία του "μεγάλου κενού" στην κορυφή της οθόνης (απ' το screenshot του
  χρήστη) δεν επιβεβαιώθηκε με σιγουριά — πιθανότατα βελτιώνεται απλά με την προσθήκη
  ουσιαστικού header περιεχομένου εκεί, αλλά δεν αποκλείεται να χρειαστεί περαιτέρω
  διόρθωση αν ο χρήστης το ξαναδεί μετά το update.

### 27. Auto-landscape v2.1: κρύβει και το page header (v1.8.2)
Ο χρήστης έστειλε screenshot από build #42 (auto-landscape v2): τα system bars ήταν
κρυμμένα (πρόοδος), αλλά το header του YouTube (λογότυπο/search/menu) παρέμενε ορατό και
το βίντεο δεν γέμιζε όλο το πλάτος — αναμενόμενο, αφού η v2 προσέγγιση δεν αγγίζει καθόλου
τη σελίδα. Ζητήθηκε .mht για να βρεθεί το σωστό selector (ίδια αποδεδειγμένη μεθοδολογία
με το feed filter/fullscreen button παλιότερα).

- **Επιβεβαιωμένο selector** από captured watch-page .mht:
  `ytm-mobile-topbar-renderer#header-bar` (το ίδιο το header element) +
  `div.mobile-topbar-header-background` (sibling, το background layer του).
- **Fix**: νέα JS function `window.__mytubeSetAutoLandscapeActive(active)` — injects ένα
  `<style>` tag μία φορά (`html.mytube-auto-landscape #header-bar,
  html.mytube-auto-landscape .mobile-topbar-header-background { display: none !important; }`)
  και toggle-άρει μια class στο `<html>`. Το native (`MainActivity.setAutoLandscapeStyling`)
  το καλεί κάθε φορά που μπαίνει/βγαίνει από το auto-landscape mode (ενότητα 25), παράλληλα
  με το hide/show των system bars.
- Καθαρά CSS visibility toggle, καμία σχέση με gesture/Fullscreen API — μηδενικό ρίσκο του
  είδους προβλημάτων που είχαμε με το παλιό (εγκαταλελειμμένο) synthetic-tap approach.

### 28. Auto-landscape v2.2: forced CSS sizing στον player (v1.8.3)
Μετά το κρύψιμο του header (ενότητα 27), ο χρήστης έστειλε δύο νέα screenshots: το header
όντως εξαφανίστηκε, αλλά το βίντεο εξακολουθούσε να μην γεμίζει όλο το πλάτος — μεγάλο
μαύρο κενό δεξιά, ίδιο μοτίβο με το πρώτο screenshot αυτού του νήματος (πριν από οποιαδήποτε
δική μας αλλαγή). Αυτό δείχνει ότι το πρόβλημα δεν είναι το header per se — ο player του
YouTube υπολογίζει το δικό του μέγεθος βάσει του "δεν είμαι σε πραγματικό fullscreen"
ανεξάρτητα από το πραγματικό μέγεθος του viewport.

- **Νέα ids/classes επιβεβαιωμένα από το ίδιο .mht**: `#player-container-id`
  (`.player-container`), `#player` (`.player-api.player-size`), `#movie_player`
  (`.html5-video-player...ytp-mweb-player...`).
- **Fix**: το ίδιο injected `<style>` (ενότητα 27) πλέον επίσης αναγκάζει αυτά τα three
  containers σε `position: fixed; top:0; left:0; width:100vw; height:100vh` με μέγιστο
  z-index, και το ίδιο το `<video>` μέσα στο `#movie_player` σε `width:100%; height:100%;
  object-fit: contain` (διατηρεί aspect ratio, δεν διαστρεβλώνει).
- ⚠️ Best-effort/πειραματικό: αν το JS του YouTube player ξαναθέτει ενεργά τα δικά του
  inline styles σε loop/ResizeObserver, θα μπορούσε να υπάρξει flicker ή το CSS μας να μην
  νικήσει πάντα — χρειάζεται νέα επιβεβαίωση από τον χρήστη.

### 29. Revert του forced player sizing (v1.8.4)
Το v1.8.3 (ενότητα 28) έκανε την οθόνη **εντελώς μαύρη** στο rotation — πιθανότατα ένα
αδιαφανές wrapper (`#player-container-id`) ανέβηκε σε full-screen/max z-index πάνω από το
ίδιο το video. Ενεργή παλινδρόμηση → αναιρέθηκε αμέσως. Μένει μόνο το header hide (ενότητα
27). Το "βίντεο δεν γεμίζει όλο το πλάτος σε auto-landscape" παραμένει ανοιχτό· επόμενη
προσπάθεια θα χρειαζόταν πιο στοχευμένη προσέγγιση (π.χ. μόνο `#movie_player` + `video`,
χωρίς τα εξωτερικά wrappers) και επιβεβαίωση από τον χρήστη.

### 30. Shorts: κενό μετά από περιστροφή (v1.8.5)
Αναφορά: αν αλλάξει ο προσανατολισμός ενώ παίζει Short, μετά την επαναφορά το βίντεο μένει
ψηλά με μαύρο κενό κάτω. Πιθανή αιτία: ο player δεν ξαναϋπολογίζει μέγεθος. Fix
(`MainActivity.nudgePageRelayout`): `window.dispatchEvent(new Event('resize'))` 300ms και
900ms μετά από κάθε `onConfigurationChanged`. Δεν επιβεβαιώθηκε σε συσκευή.
Επίσης: το "σκούρο βίντεο στα Shorts μετά από seek" θεωρείται δικό του gradient του YouTube
(η φωτεινότητα της συσκευής δεν αλλάζει)· δεν έγινε αλλαγή.

### 31. Shorts και pull-to-refresh (v1.8.6)
Το `SwipeRefreshLayout` έπαιρνε το swipe down στα Shorts (προηγούμενο short). Το injected
script στέλνει πλέον `setPullToRefreshAllowed(false)` όταν `location.pathname` ξεκινά με
`/shorts` (`onShortsPage()`), στο touchstart και στο touchend.

### 32. Σκούρη οθόνη στα Shorts μετά από seek (v1.8.7)
Screenshot: Short σκουρωμένο, με ορατή τη μπάρα προόδου (scrubbing overlay του YouTube). Υπόθεση:
το seek-nudge (ενότητα 10) καλεί `play()` στη μέση του scrubbing και το overlay μένει.
Δοκιμή: το nudge παραλείπεται όταν `onShortsPage()`. Δεν επιβεβαιώθηκε· αν επιμένει, χρειάζεται
.mht Short στην κατάσταση που είναι σκουρωμένο.

### 33. Πραγματικό fullscreen στην περιστροφή (v1.9.0) — διορθώνει το συμπέρασμα της ενότητας 25
Η ενότητα 25 έγραφε ότι το Fullscreen API "αρνείται σταθερά" οτιδήποτε synthetic. **Ήταν λάθος.**
Όλα τα παλιά logs έδειχναν tap στο CSS (400,248). Σε screenshot portrait της ίδιας συσκευής
(864px πλάτος = 448dp) το κουμπί fullscreen βρίσκεται στο (399,248): το script μετρούσε τη θέση
**πριν** η σελίδα γυρίσει σε landscape, οπότε το tap έπεφτε πάνω στο βίντεο (εξ ου και οι
ανεξήγητες παύσεις) και ποτέ στο κουμπί.

Πώς δουλεύει τώρα (χωρίς καθόλου συντεταγμένες):
1. `MainActivity.onConfigurationChanged` → κάθε 400ms ρωτάει `__mytubeArmFullscreen()`
   (`skip` / `wait` / `armed`). Περιμένει να γίνει landscape το layout και να έχει διαστάσεις το video.
2. Στο `armed` στέλνει ένα πραγματικό `MotionEvent` στο κέντρο του WebView.
3. Οι window-capture listeners του FeedScript καταπίνουν το touch (το YouTube δεν το βλέπει) και
   μέσα στο `touchend`, όπου υπάρχει user activation, κάνουν `click()` στο `button.fullscreen-icon`.
- `fullscreenFollowsRotation`: αν μπήκε ενώ ήταν ήδη landscape δεν κλειδώνει ο προσανατολισμός,
  και το γύρισμα σε portrait βγάζει από το fullscreen.
- Αποτυχία (3 taps ή 5 προσπάθειες) → `setAutoLandscape(true)`, η παλιά λύση των ενοτήτων 25/27.
- Debug log: γραμμές `MyTube[rotate]`.
- Ελέγχθηκε με το πραγματικό SCRIPT σε headless Chromium πάνω σε ψεύτικη σελίδα (όχι στο
  πραγματικό YouTube, που ζητάει CAPTCHA σε datacenter IP). Η τεχνική (Playwright + CDP
  `Runtime.evaluate` με `userGesture:false` + `Input.dispatchTouchEvent`) αξίζει να
  ξαναχρησιμοποιηθεί: πιάνει λάθη user activation χωρίς συσκευή.

### 34. Background audio, η αιτία που έλειπε (v1.10.0)
Οι ενότητες 9–10 κάλυπταν δύο από τα τρία που χρειάζονται. Ο χρήστης ανέφερε ότι ο ήχος
σταματούσε σε ~1". Το τρίτο:
- **Το Chromium παύει μόνο του το βίντεο όταν κρύβεται το παράθυρο** (`onWindowVisibilityChanged`),
  ανεξάρτητα από το τι βλέπει η σελίδα. `WindowVisibilityGate` + `PlayerWebView`: όσο ισχύει
  `holdVisible`, η αλλαγή ορατότητας δεν προωθείται στο WebView.
- Σε fullscreen η σελίδα ζει στο custom view, όχι στο WebView, γι' αυτό έχει gate και το
  `PlayerGestureLayout`.
- `holdVisible` ισχύει ακριβώς όσο τρέχει το `PlaybackService` (`MainActivity.holdPageVisible`).
- `setVideoPlaying(playing, audible)`: υπολογίζεται από όλα τα `<video>`· το service ξεκινά μόνο
  αν κάποιο ακούγεται, ώστε τα βουβά previews να μην παίζουν στο background.
- Παύση: 45" μέχρι να σταματήσει το service με την εφαρμογή στην οθόνη, 10' στο background.
- `startForegroundService` από το background πετάει `IllegalStateException` (Android 12+). Τώρα
  πιάνεται. Είναι η πιθανή αιτία της ενότητας 23 (κλήση → παύση → service σταματά → τέλος κλήσης →
  το βίντεο ξαναρχίζει → crash). Δεν έχει επιβεβαιωθεί με stack trace.
- `START_NOT_STICKY`: χωρίς τη διαδικασία δεν υπάρχει σελίδα να παίξει.
- Δεν έχει δοκιμαστεί σε συσκευή (το desktop Chromium δεν έχει αυτή τη συμπεριφορά).

### 35. Αργή εκκίνηση βίντεο: τι ξέρουμε (v1.11.0)
**Μετρημένο** (από τα seekdebug logs του χρήστη, `play` με readyState 0 → `canplay`):
κανονικά βίντεο διάμεσος 5,7" (8 δείγματα, 0,5–10,2"), Shorts 0,8" (14 δείγματα). Σε όλη την
αναμονή το readyState μένει 0, δηλαδή δεν φτάνει κανένα δεδομένο. Το script μας τρέχει ίδιο και
στα δύο, άρα δεν είναι αυτό η κύρια αιτία.

**Επιβεβαιώθηκε, βλ. ενότητα 38**: "fake buffering". Ο server του YouTube κρατάει το stream όσο θα
έπαιζε περίπου η διαφήμιση που αφαιρέσαμε. Τα Shorts δεν έχουν pre-roll.
- Επιβεβαίωση: γραμμές `MyTube[start]` στο debug log. Αν το `loadToData`/`responseToData` είναι
  μεγάλο όταν `ads>0` και μικρό όταν `ads=0` (ή με `adblock=false`), ισχύει.

**Τι ΔΕΝ μπήκε και γιατί** (έλεγχος στο uBlockOrigin/uAssets, 28/12/2026):
- `isInlinePlaybackNoAd`, `clientScreen: ADUNIT`, `params: yAEB`: όλα σχολιασμένα εκεί, δηλαδή
  εγκαταλειμμένα.
- Οι ενεργοί κανόνες (`clientScreen: CHANNEL`, `params: oAEBogYBLg` / `eAFgAQ`) ισχύουν μόνο για
  `www.youtube.com`, εναλλάσσονται όταν αποτυγχάνουν και έχουν χειρισμό για "UNPLAYABLE". Κανένας
  δεν αφορά το `m.youtube.com`. Μην μπουν στα τυφλά: μπορεί να σπάσουν κάθε βίντεο.

**Τι μπήκε**: cached προτιμήσεις (πριν: 1 σύγχρονη κλήση native σε κάθε `JSON.parse`) και `tick` το
πολύ μία φορά ανά frame. Σε συνθετικό τεστ με 600 προσθήκες στο feed: 2400 → 0 κλήσεις native,
600 → 1 σαρώσεις, 102 → 11ms σε desktop. Στη συσκευή δεν έχει μετρηθεί.

### 36. Πλήρης media ειδοποίηση (v1.12.0)
Ροή: σελίδα → `reportPlayback()` (FeedScript) → `WebAppInterface.setPlayback` → `PlaybackInfo` →
`MainActivity.updatePlaybackService` → `PlaybackControl.info` → `PlaybackService`. Αντίστροφα:
κουμπί → `PlaybackControl.send(command, value)` → `window.__mytubeControl`. Οι εντολές είναι στο
`PlaybackCommand`. Αντικατέστησε τα `setVideoPlaying`, `toggleHandler`, `__mytubeTogglePlayback`.
- **Μόνο τα controls της ειδοποίησης δεν αρκούν**: Android 13+ τα σχεδιάζει από το
  `PlaybackState`/metadata του session, παλαιότερα από τα actions της ειδοποίησης. Υπάρχουν και τα δύο.
- Τίτλος/κανάλι/id: `getVideoData()` του player, με εφεδρεία URL και `document.title`. Ο τίτλος
  μπορεί να αλλάξει χωρίς media event, γι' αυτό ελέγχεται και κάθε 1,5".
- `nowPlaying`: το τελευταίο βίντεο που **ακούστηκε**. Μένει στην παύση, ώστε ένα βουβό preview
  να μην πάρει τη θέση του.
- Προηγούμενο/επόμενο: `.player-middle-controls-prev-next-button` [0]/[1] (επιβεβαιωμένο στο .mht
  του χρήστη), με `aria-disabled`. Με θέση και όχι με label, γιατί το label αλλάζει ανά γλώσσα.
- Thumbnail: `i.ytimg.com/vi/<id>/hq720.jpg`, αλλιώς `mqdefault.jpg`.
- `pausedAt` ορίζεται μόνο στην πρώτη αναφορά παύσης, αλλιώς κάθε νέα αναφορά θα ανανέωνε το
  χρονόμετρο που σταματάει το service.
- Τα εικονίδια `ic_play` κ.λπ. είναι Material Icons (Apache 2.0).
- Η λογική της σελίδας ελέγχθηκε σε headless Chromium με ψεύτικο player. Η εμφάνιση της
  ειδοποίησης δεν έχει δοκιμαστεί σε συσκευή.

### 37. Cast σε TV με κωδικό (v1.13.0)
Το κανονικό Cast (Google Cast SDK) δεν υποστηρίζεται μέσα σε WebView και το SmartTube δεν είναι
δέκτης του. Χρησιμοποιείται το **YouTube Lounge API**, το ανεπίσημο πρωτόκολλο της «σύνδεσης με
κωδικό TV». Όλα περνούν από τους server του YouTube, όχι από το τοπικό δίκτυο.

Αρχεία (`cast/`):
- `LoungeSession`: το πρωτόκολλο. Εντολές με POST, γεγονότα της TV σε απάντηση που μένει ανοιχτή.
  Ανοίγει μόνο του νέα σύνδεση όταν χαθεί το session (400/401/410).
- `TvCast`: τι παίζει η TV, ως `PlaybackInfo`. Μόνο από το main thread. Χωρίς κλάσεις Android,
  ώστε ο ίδιος κώδικας να τρέχει και σε απλή JVM για δοκιμές.
- `TvPairingActivity` (ενότητα 39), `VideoDescription` (τίτλος μέσω oEmbed, γιατί η TV στέλνει μόνο id).

Ροή: όσο `tvCast.info != null`, το `PlaybackControl.send` πάει στην TV αντί για τη σελίδα, και οι
αναφορές της σελίδας μένουν στο `pageInfo` χωρίς να πειράζουν την ειδοποίηση. Το service μένει
ζωντανό για όλη τη διάρκεια, ακόμα και σε παύση.

Όσα δεν φαίνονται από τον κώδικα:
- Host `m.youtube.com/api/lounge` (όχι `www`): λειτουργεί το ίδιο και είναι αυτό που δοκιμάστηκε.
- Το SmartTube διαβάζει `delta=-1` στο `setVolume` ως «δεν δόθηκε». Γι' αυτό βήματα ±5.
- Κλειστή TV: η σύνδεση πετυχαίνει κανονικά, απλώς λείπει το `LOUNGE_SCREEN` από το `loungeStatus`.
- Αν σκοτωθεί η εφαρμογή της TV, ο server το δηλώνει μετά από ~117" (μετρημένο). Μέχρι τότε φαίνεται
  ανοιχτή, οπότε αν δεν απαντήσει σε 20" βγαίνει μήνυμα **χωρίς** διακοπή, μήπως είναι απλώς αργή.
- Το SmartTube ξανασυνδέεται κάθε λίγα λεπτά και λείπει για λίγο: ανοχή 6" στη σύνδεση, 15" μετά.
- Αν η TV συνδεθεί ~0,15" αφού φύγει το τελευταίο κινητό, ο server μπορεί να τη χάσει μέχρι την
  επόμενη επανασύνδεσή της. Σφάλμα του server, σπάνιο.
- Βίντεο που φορτώνει ακόμα όταν στέλνεται στην TV δεν μπορεί να παυθεί ακόμα· το
  `keepPagePausedUntil` το σταματάει όταν ξεκινήσει.
- Το κουμπί Cast είναι native (βλ. αποτυχίες των injected), στο κενό της κεφαλίδας του YouTube:
  θέση από το .mht του χρήστη για σελίδα βίντεο. Στα Shorts η θέση δεν έχει επιβεβαιωθεί.
- Στην TV η ειδοποίηση δείχνει «Αποσύνδεση» αντί για ±10", γιατί το Android 13+ έχει 5 θέσεις.

**Δοκιμές**: ο πραγματικός κώδικας Kotlin έτρεξε με τον πραγματικό server και μια ψεύτικη TV που
μιλάει όπως ο κώδικας του SmartTube (σύνδεση, εντολές, γεγονότα, απώλεια session, κλείσιμο TV).
**Δεν** δοκιμάστηκαν: πραγματικό SmartTube, η εφαρμογή YouTube της TV, το oEmbed, η ειδοποίηση και
τα κουμπιά έντασης σε συσκευή.

### 38. Αργή εκκίνηση: η αιτία και το πείραμα (v1.13.1)
**Αιτία, μετρημένη** (log του χρήστη, ίδια 5 βίντεο, 1080p). Με αποκλεισμό: `ads=7/6/6` →
`loadToData` 4,4/9,1/9,7", `ads=0/0` → 0,7/0,2". Χωρίς αποκλεισμό: 0,02-0,22" πάντα, με 0-7
διαφημίσεις. Ο server κρατάει το βίντεο όσο περίπου θα έπαιζε η διαφήμιση που αφαιρέσαμε. Η αφαίρεση
από την απάντηση έρχεται πολύ αργά· πρέπει να μη μπει ποτέ.

**Πείραμα** (`startExperiment`, κλειστό): οι τρεις ενεργοί τρόποι του uBlock Origin για το
`www.youtube.com` (28/12/2026), με αλλαγή του αιτήματος στο `JSON.stringify`: `clientScreen: CHANNEL`,
`params: oAEBogYBLg`, `params: eAFgAQ`. Άγνωστο αν ισχύουν στο `m.youtube.com`, γι' αυτό εναλλάσσονται
και το `[start]` γράφει `try=`:
- `none`: δεν είδαμε αίτημα (π.χ. η σελίδα άνοιξε κατευθείαν στο βίντεο).
- `/watch`: ήταν μέσα σε `get_watch`. `/had-params`: αντικαταστάθηκαν υπάρχοντα `params`.
- `gave-up`: απέτυχε (άρνηση ή 15" χωρίς δεδομένα) και ξαναφορτώθηκε με κανονικό αίτημα.

**1ο αποτέλεσμα** (log του χρήστη, 9 βίντεο, 3 ανά τρόπο): `channel` ads=0/6/6, `oaeb` ads=0/0/4,
`eafg` ads=0/0/0 με `loadToData` 0,5/0,4/0,6". Αλλά από το πρώτο `eafg` και μετά: χωρίς ήχο και χωρίς
overlay controls (το tap κάνει μόνο play/pause).

**v1.14.0**: μόνο το `eafg`, πάντα πίσω από τον διακόπτη. **Υπόθεση**: το YouTube το χειρίζεται σαν
προεπισκόπηση, οπότε αφαιρούνται `playerConfig.inlinePlaybackConfig` και `audioConfig.muteOnStart`
(`undoPreviewMode`). Τα ονόματα είναι από μνήμης, δεν τα έχουμε δει σε απάντηση του m.youtube.com. Γι'
αυτό γράφονται `MyTube[config]` (το `playerConfig` όπως ήρθε) και `muted=`/`player=` στο `[start]`: σύγκρινε
βίντεο με τον διακόπτη ανοιχτό και κλειστό για να βρεις τι πραγματικά αλλάζει.
Η σίγαση έμενε γιατί το `volumechange` της σελίδας αποθηκευόταν ως προτίμηση. Τώρα αποθηκεύεται μόνο
έως 1" μετά από άγγιγμα, και το κλειδί έγινε `video_muted_2` για να σβήσει η λάθος τιμή.
**Επιβεβαιώθηκε** (log του χρήστη στο v1.14.0, «όλα καλά»): το `muteOnStart:true` υπάρχει μόνο στις
απαντήσεις `eafg`, ενώ `inlinePlaybackConfig` δεν φάνηκε σε καμία. 5/5 βίντεο `eafg`: ads=0, `loadToData`
0,05-0,3", `muted=false`. Χωρίς τη δοκιμή: ένα με 4 διαφημίσεις και 4,5", ένα χωρίς διαφημίσεις και 0,04".
**Μόνιμη από v1.15.2** με συμφωνία του χρήστη: `Prefs.fastStart`, προεπιλογή ανοιχτή, νέο κλειδί
`fast_start` ώστε να μη μετράει η παλιά τιμή της δοκιμής. Ο διακόπτης μένει για διάγνωση.
Αν ξαναχαλάσει, επόμενη ιδέα: να ξεκινάει η διαφήμιση και να πηδιέται αμέσως. Προσοχή τότε στο
`skipVideoAd`, που με το `.ytp-ad-module` μπορεί να τελειώσει το κανονικό βίντεο.

### 39. Νέα εμφάνιση (σε εξέλιξη)
Ο χρήστης ζήτησε πιο μοντέρνο και touch friendly UI, με mockups πρώτα. Αρχές: στόχοι αφής 48dp+,
λευκό για την κύρια ενέργεια, γκρι για τις άλλες, κόκκινο μόνο για πρόοδο/σήμα.

**Έγινε (v1.14.0)**: Ρυθμίσεις, σύνδεση TV, τηλεχειριστήριο TV.
- `ui/SettingRow`: μία γραμμή των Ρυθμίσεων (attrs στο `attrs.xml`). Πατιέται όλη· ο διακόπτης μόνο
  δείχνει την κατάσταση.
- `ui/Sheets.kt`: όλα τα φύλλα από κάτω (`createSheet`, `showChoiceSheet`, `showTextSheet`).
- `cast/TvPairingActivity` (αντί για dialog): τα 4 κουτιά δείχνουν ό,τι γράφεται σε ένα αόρατο
  `EditText` από πάνω τους.
- `cast/TvRemoteSheet`: το ενημερώνει το `castListener.onCastChanged` της `MainActivity`.
- `Theme.MyTube.Native` (πάντα σκούρο) μόνο για τις δικές μας οθόνες. Η `MainActivity` μένει DayNight
  επίτηδες: από το theme της το WebView λέει στο YouTube αν θέλουμε light ή dark.

- **Αρχική** (`HomeLayout`: `cards` προεπιλογή, `list`): μόνο CSS (`HOME_CSS` στο `FeedScript.kt`), που
  ισχύει όσο το `<html>` έχει `data-mytube-home`, δηλαδή μόνο στο path `/`. Στηρίζεται στο .mht του
  χρήστη: `ytm-rich-item-renderer.rich-item-single-standard-column > yt-lockup-view-model`. Αν το
  YouTube αλλάξει τα ονόματα, απλώς δεν θα κάνει τίποτα.
- Παγίδες: `shouldRemoveExpandedCorners` κόβει τις γωνίες των φύλλων· το `SwitchCompat` αγνοεί τα inset.

Σελίδα βίντεο και μπάρες στο fullscreen: βλ. 41. Ο player και το ύψος της κεφαλίδας του YouTube δεν
αλλάζουν (βλ. v1.8.3).

### 40. Build και screenshots στο cloud session
Το περιβάλλον «MyTube» επιτρέπει το `dl.google.com`, άρα το πλήρες build γίνεται και εκεί (SDK 34 +
build-tools 34.0.0 με το χέρι, `/opt/gradle`). Το Maven Central απαντά 429 (όριο ανά IP): λίγοι
workers και αραιές επαναλήψεις. Οι οθόνες φωτογραφίζονται με Robolectric (native graphics, PixelCopy), εκτός repo.

### 41. Σελίδα βίντεο και χειρονομίες πλήρους οθόνης (v1.15.0)
- **Σελίδα βίντεο**: `WATCH_CSS` στο `FeedScript.kt`, όσο το `<html>` έχει `data-mytube-watch` (μόνο στο
  `/watch`) και μόνο σε κατακόρυφη οθόνη. Στηρίζεται στο .mht του χρήστη. Το YouTube δείχνει μόνο το
  εικονίδιο του καναλιού· το όνομα και οι συνδρομητές έρχονται από το `aria-label` του.
- **Πλήρης οθόνη**: το `PlayerGestureLayout` αναγνωρίζει τη χειρονομία, το `FullscreenControls` την
  εκτελεί, το `ui/GesturePill` δείχνει την τιμή (βλ. 46). Κάθε τιμή υπολογίζεται από την αρχή του συρσίματος και δεν
  ξαναδιαβάζεται στη διάρκειά του (η ένταση έχει μόνο ~15 βήματα).
- **Seek**: ένα `seekTo` στο τέλος, κανένα αν ακυρωθεί. Μένουν στον player: το κάτω 25% της οθόνης (η
  μπάρα του YouTube), το παρατεταμένο πάτημα (διπλή ταχύτητα), δύο δάχτυλα, τα live.

### 42. Είσοδος στις Ρυθμίσεις (v1.15.1)
Ο χρήστης ζήτησε γρανάζι στην αρχική πάνω δεξιά και μετά το άλλαξε: το γρανάζι του YouTube στη σελίδα
«You» (`/feed/library`) να ανοίγει τις δικές μας. Είναι `a[href="/select_site"]` μέσα στο
`ytm-mobile-topbar-renderer`, ίδιο σε κάθε γλώσσα (ελεγμένο στη ζωντανή σελίδα, χωρίς σύνδεση). Το
`FeedScript.kt` πιάνει το click και καλεί `openSettings()`. Η γραμμή «Ρυθμίσεις YouTube» ανοίγει το
`/select_site` στη `MainActivity`. Το παλιό κουμπί στο `/select_site` μένει ως εφεδρεία: αν αλλάξει ο
σύνδεσμος, το γρανάζι οδηγεί πάλι εκεί και από εκεί στις δικές μας.

**Επιστροφή (v1.15.4)**: η `MainActivity` είναι singleTask, άρα οι δικές μας Ρυθμίσεις κλείνουν όταν ανοίγει
το `/select_site`. Με το `EXTRA_FROM_APP_SETTINGS` θυμάται από πού ήρθε, και το `returnToAppSettings()` τις
ξανανοίγει με το «πίσω» του κινητού, το βελάκι της σελίδας (`leaveYouTubeSettings`) και το κουμπί μας.

### 43. Χώρος στην αρχική και απόκρυψη στοιχείων
Τα tags των 40dp με κενά 12px (v1.14.0) φάνηκαν στον χρήστη πολύ αραιά: εκεί μετράει η πυκνότητα
περισσότερο από το μέγεθος αφής. v1.15.2: ύψος 32px, κενό 6px, γραμμή 40px αντί για 50 (`HOME_CSS`).
Τα ~66dp από πάνω είναι η μπάρα κατάστασης, με ώρα και μπαταρία κανονικά ορατές (σε κάποια στιγμιότυπα
βγαίνει άδεια). Μένει όπως είναι.

Η απόκρυψη στοιχείων έγινε στο v1.16.0, βλ. 47.

### 44. Ενημέρωση ενώ βγαίνει νέο build (v1.15.3)
Το CI σβήνει το release `latest` και το ξαναφτιάχνει, άρα το APK του προηγούμενου build παύει να υπάρχει,
και για λίγα δευτερόλεπτα δεν υπάρχει κανένα. Γι' αυτό το `UpdateInstaller.withLatest` ξαναβρίσκει το
τελευταίο build τη στιγμή της λήψης και ξαναπροσπαθεί έως 5 φορές, κάθε 6", μόνο σε 404.

### 45. Αναλαμπή της σελίδας στη στροφή (v1.15.5)
Στη στροφή, το YouTube στήνει πρώτα οριζόντια διάταξη με στήλη δίπλα στο βίντεο, και φαινόταν μέχρι να μπει
η πλήρης οθόνη (η πρώτη ερώτηση γινόταν μετά από 400ms). Τώρα: μαύρο κάλυμμα (`rotationCover`) από το
`onConfigurationChanged`, μόνο στο `/watch` με μη κάθετο βίντεο, έως 200ms μετά το `enterFullscreen`. Φεύγει
επίσης σε `skip`, αποτυχία, επιστροφή σε portrait και πάντα μετά από 2,4". Οι ερωτήσεις γίνονται κάθε 60ms
(πριν 400ms) και το όριο για την εφεδρική λύση μετριέται σε χρόνο (2").

### 46. Ένδειξη χειρονομιών και εύρος του seek (v1.15.6)
Στον χρήστη δεν άρεσαν οι μεγάλες κάθετες μπάρες (έπεφταν πάνω στον χρόνο του YouTube) ούτε το κουτί του
seek στο κέντρο (το κάλυπτε το δάχτυλο). Τώρα ένα `GesturePill` πάνω στο κέντρο για όλα. Το seek των 2
λεπτών ήταν λίγο: απόσταση = `f*L + f*|f|*(D-L)`, όπου `f` το μέρος του πλάτους, `D` η διάρκεια και
`L = min(D, 2')`. Δηλαδή ξεκινάει με την παλιά ταχύτητα και σε όλο το πλάτος καλύπτει όλο το βίντεο.

### 47. Απόκρυψη στοιχείων (v1.16.0)
- `HideableElement` (id + γραμμή Ρυθμίσεων) → `Prefs.isHidden` → `getHiddenElements()` → το `<html>` παίρνει
  `data-mytube-hide="tags related …"` και αναλαμβάνει το `HIDE_CSS` στο `FeedScript.kt`. Για νέο στοιχείο:
  μία τιμή στο enum, μία γραμμή στο layout, ένας κανόνας στο `HIDE_CSS`.
- Κάθε κανόνας ισχύει μόνο στη σελίδα του (`data-mytube-home` / `data-mytube-watch`). Το κουμπί Shorts παντού.
- Τα posts με εικόνες μένουν με τον παλιό τους μηχανισμό (`applyFilter`) και προτίμηση.
- Η κάρτα των σχολίων φιλοξενεί και το «Ask»: κρύβονται μαζί. Με τα tags κρύβεται και η πυξίδα (Explore).
- Αφαιρέθηκαν από το log τα `[seekdebug]` και `[config]`. Μένουν `[start]`, `[try]`, `[rotate]`.

### 48. Τι περιμένει από τον χρήστη
- Δοκιμή Cast σε πραγματική TV με SmartTube, και η θέση του κουμπιού Cast στα Shorts.
- Shorts σε landscape: θέλει .mht από Short.
- Γνώμη για τη στροφή σε πλήρη οθόνη (45) και τις χειρονομίες (46).

### 49. Σχόλια (v1.17.0)
- `COMMENTS_CSS` στο `FeedScript.kt`, χωρίς περιορισμό σελίδας. Οι κανόνες θέλουν `html` μπροστά: το CSS του YouTube
  φορτώνει μετά και με ίδια ειδικότητα κερδίζει (φάνηκε μόνο στο κινητό). Το πάτημα στο όνομα κάνει κλικ στο link της
  εικόνας (μόνο αυτό οδηγεί στο κανάλι), στον ίδιο listener με το γρανάζι.
- Το YouTube έχει και διάταξη με απαντήσεις κάτω από απαντήσεις (`…SubThreadsEnabled`), με γραμμές που
  εξαρτώνται από τα μεγέθη. Εκεί δεν αλλάζουμε μεγέθη εικόνων και κενά.
- «Friendly» όνομα δεν γίνεται: τα δεδομένα των σχολίων έχουν μόνο το @handle (`authorText`).
- Απάντηση σε απάντηση: γίνεται ήδη. Όλο το σχόλιο είναι ένα κουμπί που ανοίγει μενού (Reply, Like, Dislike,
  Report), όπου κι αν πατήσεις, άρα και στα εικονίδια.
- Σε .mht με σχόλια η διάταξη χαλάει: το YouTube έχει κουμπί μέσα σε κουμπί και ο parser τα χωρίζει. Θέλει
  αλλαγή του `<button class="YtmCommentRendererContent">` σε `<div>` πριν το ανοίξεις.

### 50. Απαντήσεις με εσοχές (v1.18.0)
- Το YouTube δείχνει τις απαντήσεις στη σειρά, με χρονολογική σειρά. `applyReplies` στο `FeedScript.kt`: αν το
  κείμενο αρχίζει με @όνομα κάποιου από τη συζήτηση, μπαίνει κάτω από το τελευταίο προηγούμενο δικό του.
  Αλλάζει μόνο το CSS (`order`, `data-mytube-depth`), δεν μετακινούνται στοιχεία. Μέχρι 3 επίπεδα εσοχής.
- Χωρίς @όνομα μένουν στο πρώτο επίπεδο, επίτηδες: η σελίδα δίνει μόνο πόσες απαντήσεις έχει μια απάντηση,
  όχι ποιες, και μια λάθος εικασία είναι χειρότερη. Στο .mht με 22 απαντήσεις η μία έχει «1» χωρίς όνομα από κάτω.
- Ελέγχθηκε με log από το κινητό (v1.19.0) και αφαιρέθηκε η καταγραφή: κάθε απάντηση έχει id
  `<αρχικό σχόλιο>.<δικό της>`, χρονολογική σειρά και `replyCount`, αλλά κανένα πεδίο για τον γονιό της.
  Το desktop site του χρήστη (συνδεδεμένος) δείχνει τις σωστές εσοχές. Δοκιμάστηκε από εδώ `youtubei/v1/next` με
  client WEB χωρίς σύνδεση: δίνει `commentViewModel` και `replyLevel`, αλλά όλα επίπεδο 1, άρα θέλει σύνδεση.
- **Δοκιμάστηκε και αφαιρέθηκε** (v1.20.0–1, με συγκατάθεση του χρήστη): αιτήματα `next` ως client WEB, με τη
  σύνδεσή του (`logged_in=1`), και με το token της κινητής σελίδας και με όλα τα βήματα του desktop. Πάντα επίπεδες
  απαντήσεις. Ούτε με desktop User-Agent χωρίς σύνδεση. Άρα δίνονται μόνο μέσα στο www.youtube.com. Μην το ξανακάνεις
  χωρίς νέο στοιχείο. Μόνη ιδέα που μένει: κρυφό WebView με ολόκληρο το desktop site, πολύ βαρύ για το όφελος.

### 51. Πλαίσιο απάντησης (v1.19.0)
- Ο χρήστης θέλει να βλέπει τα σχόλια όσο γράφει. Το popup του YouTube (`#dialog-container` στο `<body>`) γίνεται
  με `REPLY_CSS` λωρίδα κάτω, χωρίς scrim. Δεν μετακινείται ακριβώς κάτω από το σχόλιο, γιατί ανήκει σε άλλο
  σημείο του DOM. `applyReplyBox` γράφει το όνομα, εστιάζει και φέρνει το σχόλιο πάνω από τη λωρίδα.
- Όσο είναι ανοιχτό, τα κλικ σε σχόλια αγνοούνται (θα άνοιγε μενού και θα χανόταν το κείμενο), εκτός «Read more».
- Λόγω edge-to-edge το πληκτρολόγιο σκέπαζε τη σελίδα: το `rootContainer` παίρνει κάτω padding όσο το ime.
- Το `focus()` από JS δεν ανοίγει το πληκτρολόγιο: το ζητάει η εφαρμογή (`showKeyboard`), 3 φορές μέσα σε 350ms.

### 52. Σχόλια στα Shorts (v1.21.0)
- Το YouTube τα ανοίγει από το 30% της οθόνης. `SHORT_COMMENTS` στο `FeedScript.kt`: `top: 0`, ύψος 100%. Μόνο για
  σχόλια, όχι για την περιγραφή. Στη σελίδα βίντεο μένουν κάτω από το βίντεο, για να φαίνεται.
- `setCommentsCoverPage` κρύβει το Cast, που είναι native και θα έπεφτε από πάνω. Μηδενίζεται στο `onPageStarted`.
- Τα Shorts ανοίγουν με Playwright στη ζωντανή σελίδα χωρίς σύνδεση, μαζί με τα σχόλιά τους.
- Το κλείσιμο με σύρσιμο είναι του YouTube (`translateY` στο `.engagement-panel-container`) και δουλεύει και από πάνω:
  μόνο από τη γραμμούλα/επικεφαλίδα, γιατί μέσα στη λίστα το σύρσιμο κάνει scroll.
- **Δύο κινήσεις** (v1.22.0): το `--mytube-comments-top` στο panel είναι `0px` ή `30%` (η αρχική θέση του YouTube). Το
  σύρσιμο από πάνω, και το προς τα πάνω, το χειρίζεται το `commentsDrag` (ακροατές στο `window`, σε capture, με
  `stopImmediatePropagation`). Το κλείσιμο από τη μέση μένει στο YouTube. Στη μέση το Cast φαίνεται.
- **v1.22.1**: ανοίγουν στο `30%` (επιθυμία του χρήστη), όχι ολόκληρα. Ολόκληρα μόνο με σύρσιμο προς τα πάνω.
- **v1.23.0, τελική επιλογή του χρήστη**: ανοίγουν ολόκληρα. Το panel έρχεται άδειο και η κεφαλίδα των σχολίων ~270ms
  μετά, οπότε με σκέτο `:has(...)` φαινόταν διπλό βήμα. Γι' αυτό το πάτημα του κουμπιού (πρώτο απλό `button-view-model` στο
  `reel-action-bar-view-model`) βάζει `data-mytube-comments-pressed` στο `<html>` και το CSS τα ανεβάζει με animation.
- Σύρσιμο: πάνω από 25% της οθόνης κλείνει, από κεφαλίδα ή λίστα. Μικρότερο από την κεφαλίδα: μέση και μετά κλείσιμο.
  Στη λίστα μόνο με `scrollTop` 0, με `touch-action: pan-down`, αλλιώς ο browser κρατάει την κίνηση για scroll.

### 53. Σίγαση που έμενε στα Shorts (v1.23.0)
- Log του χρήστη: `shorts=true ... muted=true` σε κάθε Short, και μετά από επανεκκίνηση. Το όριο «έως 1" μετά από
  άγγιγμα» (v1.13.2) δεν αρκεί στα Shorts, όπου κάθε αλλαγή βίντεο είναι άγγιγμα.
- Τώρα: αποθήκευση μόνο στο `/watch` και μόνο με πάτημα μέσα στο `.player-container` (τα
  κουμπιά του κινητού είναι στο `#player-control-container`, δίπλα στο `#movie_player`, όχι μέσα). Στα Shorts η σίγαση ούτε αποθηκεύεται
  ούτε εφαρμόζεται, αφού δεν έχουν κουμπί για να αναιρεθεί. Κλειδιά `video_muted_3`, `video_volume_2`.

### 54. Back πάνω σε Short (v1.23.1)
- Το YouTube δεν βάζει το panel στο ιστορικό, οπότε το `goBack()` έφευγε από το Short. Η σελίδα δηλώνει `setShortPanelOpen`
  και το `onKeyDown` καλεί `__mytubeBack()`: κλείνει ένα πράγμα τη φορά. Αν γυρίσει `false`, γίνεται το κανονικό back.

### 55. Links από το Messenger και κοινοποίηση (v1.24.0)
- Ο χρήστης είχε και τις 5 διευθύνσεις τσεκαρισμένες, αλλά το link από το Messenger άνοιξε στον browser. Άρα δεν πέρασε από
  την επιλογή του Android, και αυτό δεν διορθώνεται από εδώ. Λύση: `ACTION_SEND` (`text/plain`) στη `MainActivity`.
- `YouTubeLinks.kt`: βρίσκει το πρώτο link του YouTube στο κείμενο, και μέσα σε `l.facebook.com`/`l.messenger.com` (`u=`).
  Δέχεται μόνο διευθύνσεις του YouTube, και για τα VIEW, ώστε άλλη εφαρμογή να μη φορτώνει ό,τι θέλει στο WebView.
- Η κατάσταση στη σειρά `rowLinks` έρχεται από το `DomainVerificationManager` (Android 12+). Πριν από αυτό, χωρίς υπότιτλο.

### 56. Τίτλοι στα Shorts ενός καναλιού (v1.24.0)
- Το YouTube αφήνει άδειο το `h3.shortsLockupViewModelHostMetadataTitle` (και χωρίς τον κώδικά μας). Ο τίτλος υπάρχει μόνο στο
  `aria-label`: «τίτλος, 11 χιλιάδες προβολές - αναπαραγωγή Short». Το `applyShortTitles` κόβει από το τελευταίο «, » (τα δεκαδικά
  «5,3» δεν έχουν κενό) και το CSS τον δείχνει με `::before`. Αν το YouTube βάλει τίτλο, ο δικός μας δεν μπαίνει.

### 57. Σίγαση σε ένα μόνο Short (v1.24.1)
- Log του χρήστη στη v1.24.0: 22 βίντεο με `muted=false` και ένα Short με `muted=true`, το μόνο αργό (`loadToData=2310`). Η σίγαση μπήκε
  αφού είχε τρέξει το `applyPreferredVolume` (μία φορά, στο `loadedmetadata`). Ποιος κώδικας του YouTube το κάνει δεν το ξέρουμε.
- `restoreSound`: στο `playing` και 300ms μετά από `volumechange`, με `player.unMute()` και `video.muted=false`, έως 3 φορές ανά βίντεο.
  Στο `/watch` όχι αν ο χρήστης άγγιξε τον player ή έχει επιλέξει σίγαση. Γράφει `MyTube[sound]` στο log.
- Δοκιμές χωρίς σύνδεση: το «Watch in YouTube app» βάζει `inert` στο `ytm-app`, άρα οι δοκιμές με άγγιγμα το αφαιρούν.

### 58. Προφίλ πάνω από τα σχόλια (v1.25.0)
- Το back του YouTube ξαναχτίζει τη σελίδα χωρίς ανοιχτά σχόλια. Αντί για επαναφορά, το προφίλ ανοίγει σε **δεύτερο WebView** από πάνω
  (`ChannelPage.kt`) και η σελίδα από κάτω δεν αλλάζει. Μόνο για πατήματα μέσα σε `ytm-comment-renderer`, σε `/watch` και `/shorts/`.
- Το δεύτερο WebView δείχνει μόνο κανάλια. Ό,τι άλλο πατηθεί εκεί (βίντεο, κάτω μπάρα) κλείνει το προφίλ και ανοίγει στο κύριο, που έχει τον
  player, το background και το Cast. Τότε το back γυρίζει στο βίντεο αλλά όχι στα σχόλια (γνωστό όριο).
- Το κανονικό βίντεο συνεχίζει να παίζει από κάτω. Το Short σταματά και συνεχίζει με το κλείσιμο.
- `YouTubeWebView.kt`: οι κοινές ρυθμίσεις των δύο WebView.

### 59. Τετράγωνα βίντεο στο γύρισμα (v1.25.1)
- Log του χρήστη: `[rotate] state=skip` σε βίντεο 1:1. Το `__mytubeArmFullscreen` είχε `>=` και το περνούσε για κάθετο. Παντού αλλού
  κάθετο σημαίνει ύψος **μεγαλύτερο** από πλάτος. Τα πραγματικά κάθετα στο `/watch` μένουν `skip`.

### 60. Όρθια μετά την πλήρη οθόνη, πιο σύντομο μαύρο (v1.26.0)
- Έξοδος σε landscape: `holdUpright()` κλειδώνει `PORTRAIT` μέχρι το **ίδιο το κινητό** να σταθεί όρθιο (`OrientationEventListener`, ±20° για
  400ms) και μετά `UNSPECIFIED`. Αλλιώς ο αισθητήρας θα το γύριζε αμέσως πάλι σε πλήρη οθόνη. Μαύρο κάλυμμα μέχρι να στηθεί η σελίδα.
- Είσοδος: το `__mytubeArmFullscreen` δεν περιμένει πια οριζόντια διάταξη και η πρώτη ερώτηση γίνεται μέσα στο `onConfigurationChanged`.
  Το κάλυμμα φεύγει όταν το βίντεο γεμίσει την οθόνη (`__mytubeFullscreenReady`), το πολύ σε 300ms (πριν: πάντα 200ms).
- Log: `[rotate] black for Nms`, η συνολική διάρκεια του μαύρου.

### 61. Cast: επιλογή TV, σύνδεση πριν το βίντεο (v1.27.0)
- Δοκιμάστηκε από τον χρήστη σε πραγματική TV: το Cast δουλεύει.
- `Prefs.tvs`: λίστα, η τελευταία που χρησιμοποιήθηκε πρώτη (διαβάζει και το παλιό `tv_screen_id`). Το κουμπί ανοίγει επιλογή TV και
  δεν συνδέεται ποτέ μόνο του. Μετά από ζευγάρωμα με κωδικό συνδέεται αμέσως.
- `TvCast.connectedTv` χωρίς `info` = συνδεδεμένη, χωρίς βίντεο. Τότε το κουμπί δείχνει φύλλο με «Αποσύνδεση», όχι χειριστήριο.
- `castNewVideo()`: νέο βίντεο στο `/watch` πάει στην TV. Όχι στο back (θέση στο `copyBackForwardList`), όχι στα Shorts.
- Το κουμπί φαίνεται έξω από βίντεο μόνο αν υπάρχει ζευγαρωμένη TV, **είτε είναι ανοιχτή είτε όχι**. Αν είναι κλειστή, το λέει στη σύνδεση.
- Το script πέρασε τα 64KB που επιτρέπει η Java σε σταθερά: `FIRST_HALF` + `SECOND_HALF`, ενώνονται στην εκτέλεση.

### 62. Το κουμπί Cast μέσα στη μπάρα του YouTube (v1.27.1)
- Το native κουμπί εμφανιζόταν πάντα σε άλλο καρέ από τα εικονίδια της μπάρας, και ο χρήστης το έβρισκε ενοχλητικό. Αφαιρέθηκε.
- Τώρα είναι `::before` του κουμπιού αναζήτησης (`CAST_CSS`), μόνο CSS: δεν χάνεται όταν το YouTube ξαναχτίζει τη μπάρα. Το `:has(svg)`
  το κρατά μέχρι να μπει και ο φακός (~130ms μετά το κουμπί). Στα Shorts η μπάρα είναι άλλο στοιχείο (`ytTopBarViewModelSearchButton`).
- Το πάτημα φτάνει ως πάτημα της αναζήτησης, αριστερά από την αρχή της: `onCastTouch` → `openCast()`.
- Κατάσταση στο `html[data-mytube-cast]` (`none`/`paired`/`connected`): `getCastState()` στη φόρτωση, `__mytubeSetCastState` σε αλλαγές.
- Στα αποτελέσματα αναζήτησης δεν υπάρχει κουμπί αναζήτησης, άρα ούτε Cast.
- v1.27.2: το γρανάζι της σελίδας «Εσύ» μπαίνει τρίτο από δεξιά (`order: -1`), για να μη μετακινεί τα άλλα δύο. Ζητήθηκε από τον χρήστη.
- v1.27.3 → v1.27.4: το ⋮ μπήκε κι αυτό τρίτο από δεξιά και **ο χρήστης το απέρριψε**: μένει τέρμα δεξιά. Το «Open App» μένει αριστερά
  από όλα (`order: -2`, ο τίτλος στα κανάλια `-3`).
- Στα Shorts το YouTube δίνει **δύο** μπάρες (A/B): `yt-top-bar-view-model`, ή `.shorts-topbar` όπου το ⋮ ανήκει στο κάθε Short.

### 63. Κλείδωμα όρθιας σελίδας που δεν έφευγε (v1.27.3)
- Σύμπτωμα: μετά από έξοδο στο πλάι, στα επόμενα βίντεο καμία γραμμή `[rotate]`, η οθόνη δεν γύριζε. Το `holdUpright` (60) ζητούσε
  ±20° από όρθιο για 400ms, και αγνοούσε το ξαπλωτό (-1). Όποιος κρατά το κινητό γερτό έμενε κλειδωμένος.
- Τώρα αρκεί να **μην είναι στο πλάι** (πάνω από 40° μακριά από το 90/270) για 200ms, ή ξαπλωτό. Το Android θέλει περισσότερη κλίση για
  να γυρίσει από όρθιο. Ο `OrientationEventListener` σιωπά αν είναι ξαπλωτό από την αρχή: χωρίς αναφορά σε 1", ξεκλειδώνει.
- Log: `[rotate] free to turn`.

### 64. Τρεμόπαιγμα καρτών στο scroll (v1.27.5)
- Είναι του YouTube: `yt-touch-feedback-shape` (Fill + Stroke) ανάβει στο άγγιγμα και σβήνει στο scroll. Το `CARD_PRESS_CSS` κρύβει μόνο
  την εμφάνιση στις κάρτες (`visibility`, γιατί το στοιχείο χειρίζεται και τα πατήματα). Στα κουμπιά μένει.

### 65. Διάφανη επάνω μπάρα στο scroll (v1.27.6)
- Στα βίντεο το YouTube έχει `#header-bar[ambient-topbar=true]` (διάφανη) στην κορυφή και `false` στο scroll. Όσο η λίστα του με ανοιχτά
  μενού/παράθυρα δεν είναι άδεια, διαβάζει το `body.style.top` αντί για το scroll. Αν κάτι μείνει εκεί αφού κλείσει, η μπάρα κολλάει διάφανη.
- Ένας `MutationObserver` γυρίζει το `true` σε `false` όταν `scrollY >= 24`. Ποιο μενού έμεινε στη λίστα του χρήστη δεν βρέθηκε.

### 66. Mini player και ουρά (v1.28.0, v1.29.0)
Αρχή που ζήτησε ο χρήστης: **όπως η εφαρμογή του YouTube**, με μπάρα κάτω (όχι το κινούμενο παράθυρο). Στη v1.28.0 υπήρχαν εικονίδιο στην
επάνω μπάρα, ▶/+ πάνω στις εικόνες, και το πίσω έκλεινε το βίντεο· αφαιρέθηκαν στη v1.29.0.
- **Δύο σελίδες**: το `webView` (μέσα στο `PlayerFrame`) έχει πάντα τον player. Το `BrowsePage` είναι δεύτερο WebView από πίσω, φτιάχνεται
  την πρώτη φορά και μένει, ώστε η λίστα να βρίσκεται όπως έμεινε. Το βίντεο **δεν μετακινείται ούτε ξαναστήνεται**: όλη η σελίδα του
  ζωγραφίζεται μικρότερη πάνω στη μπάρα, κομμένη στον player (`MiniPlayer.place`). Τα αγγίγματα περνούν στα από κάτω (`ignoresTouches`).
- Καταστάσεις: `browsing` (βλέπει το `BrowsePage`) και `inMini` (με βίντεο στη μπάρα). Στη σελίδα: `miniState` στο FeedScript.kt.
- **Πίσω** σε `/watch`: πρώτα `closeOnWatch` (μενού, απάντηση, σχόλια), μετά `minimize`. Αν ο player δεν έχει φορτώσει, και στα Shorts:
  `goBackFromPlayer`, όπου `historyBeforeBrowsing` λέει ως πού πάει το ιστορικό πριν τη λίστα. Στην αρχή της λίστας με βίντεο στη μπάρα η
  εφαρμογή πάει στο παρασκήνιο.
- **Σύρσιμο** (από v1.30.1): το αναγνωρίζει το `PlayerFrame`, native. Η σελίδα λέει μόνο από πριν πού είναι το βίντεο (`reportPullBox`). Στη
  v1.29.0 το αναγνώριζε η σελίδα, αλλά με βίντεο που παίζει απαντά αργά και προλάβαινε το pull to refresh· τώρα αυτό δεν ξεκινά ποτέ από το
  βίντεο (`touchedVideo`). Συντεταγμένες οθόνης (`rawY`), γιατί οι δικές του μικραίνουν μαζί με το βίντεο.
- Το βελάκι (`::before` του `#player-control-overlay.fadein`) και η γραμμή της ουράς στο μενού (`::before`/`::after` του
  `.ytSpecBottomSheetLayoutBottomSheetContent`, κοινό σε όλα τα μενού) είναι CSS, όπως το Cast, για να μην τα σβήνει το YouTube· τα πατήματα
  στο `onDrawnTouch`. Ποιο βίντεο αφορά το μενού: `menuVideo`, από το κουμπί ⋮ που πατήθηκε.
- Βίντεο που πατιέται στο `BrowsePage` ανοίγει στον player (`openVideo`)· ό,τι δεν είναι link πιάνεται στο `doUpdateVisitedHistory`.
- Η μπάρα πάει πάνω από τα tabs του YouTube και κρύβεται με ανοιχτό μενού ή πληκτρολόγιο (`reportBottom`).
- `PlayQueue`: στη μνήμη μόνο. Προηγείται του επόμενου του YouTube (event `ended`, κουμπί επόμενο, ειδοποίηση). Σε TV: μόνο με το «επόμενο»,
  το τέλος του βίντεο εκεί δεν το ακούμε.

### 67. Κεφάλαια και τίτλος σε πλήρη οθόνη (v1.30.0)
Επιλογές του χρήστη: στήλη **με κουμπί** (όχι πάντα ανοιχτή) και **πάνω από το βίντεο**, που δεν μικραίνει.
- `FullscreenPanel` (native), πάνω από το βίντεο και κάτω από το `GesturePill`. Η στήλη ζητά `requestDisallowInterceptTouchEvent`, αλλιώς το
  σκρολάρισμά της θα άλλαζε την ένταση. Ο τίτλος δεν πιάνει αγγίγματα. Αν μένει ανοιχτή η στήλη: `Prefs.chaptersOpen`.
- Τα κεφάλαια έρχονται στην απάντηση `next` (`playerOverlays…multiMarkersPlayerBarRenderer.markersMap[].value.chapters`) και όχι στου
  player: `keepChapters` στο FeedScript.kt, ανά videoId, γιατί η απάντηση μπορεί να έρθει πριν αλλάξει η διεύθυνση. Του πρώτου βίντεο είναι στο
  `ytInitialData`. Στην πλοήγηση έρχονται με το `get_watch` (`[{playerResponse}, {watchNextResponse}]`).
- Πότε φαίνονται τα χειριστήρια: η κλάση `fadein` του `#player-control-overlay`, με MutationObserver (`setControlsShown`).
- Χωρίς σύνδεση το Playwright δεν ζητά τα δεδομένα στην πλοήγηση από λίστα· ελέγχθηκε με πραγματικές απαντήσεις που ζητήθηκαν από τη σελίδα.
- v1.30.1: η εικόνα του καναλιού έρχεται στην ίδια απάντηση (`keepChannelPicture`) και κατεβαίνει native, πριν χρειαστεί.
- **Προσοχή με τα πατήματα κατά συντεταγμένες**: ένα `click()` από script έχει συντεταγμένες 0,0. Έτσι το πάτημα του κουμπιού πλήρους οθόνης μετά
  τη στροφή περνούσε για πάτημα στο βελάκι ελαχιστοποίησης (v1.29.0–1.30.0). Το `onDrawnTouch` αγνοεί ό,τι δεν είναι `isTrusted`.
- `PullToRefreshLayout` (v1.30.1): το SwipeRefreshLayout κοιτάζει μόνο πόσο κατέβηκε το δάχτυλο, οπότε έπιανε και τα λοξά συρσίματα σε οριζόντιες
  σειρές. Εδώ η πρώτη καθαρή κίνηση αποφασίζει, και πρέπει να είναι τουλάχιστον διπλάσια προς τα κάτω. Στα Shorts και πάνω στο βίντεο δεν
  ξεκινά ποτέ (`isAllowed`), χωρίς να περιμένει τη σελίδα να το απενεργοποιήσει.
- v1.31.0: η εικόνα ανοίγει το κανάλι όπως στην εφαρμογή του YouTube (`openChannelFromFullscreen`): έξοδος από πλήρη οθόνη, αναμονή μέχρι η σελίδα να
  δώσει τη θέση του βίντεο (`pullBox`, το πολύ 2″, αλλιώς `showChannel`), και μετά βίντεο στη μπάρα με το κανάλι στο `BrowsePage`. Αν το
  `BrowsePage` ξεκίνησε έτσι, το πίσω από το κανάλι γυρίζει στο βίντεο (`returnsToVideo`). Το id του καναλιού: `videoDetails.channelId`.

### 68. Επάνω μπάρα του βίντεο πάντα γεμάτη (v1.31.0)
Ο χρήστης δεν τη θέλει διάφανη. Κανόνας CSS στο `MINI_CSS` για το `.mobile-topbar-header`, που αντικαθιστά και τον MutationObserver του
`ambient-topbar` (ενότητα 65): καλύπτει και την κορυφή και το κόλλημα κατά το σκρολάρισμα.

### 69. Κεφάλαια με το κουμπί του YouTube (v1.31.1)
Το κουμπί που είχε προστεθεί ήταν περιττό: ο player έχει δικό του (`.ytwPlayerTimeDisplayPlayerBarButton`, με το όνομα του κεφαλαίου). Σε πλήρη
οθόνη στο πλάι το πάτημά του ανοίγει το `FullscreenPanel` (`toggleChapters`)· αλλού, ή χωρίς κεφάλαια, μένει του YouTube.
**Πριν προστεθεί κουμπί, έλεγχος αν το YouTube έχει ήδη.** Μετά από επιλογή, το κεφάλαιο μένει σημειωμένο μέχρι να φτάσει εκεί το βίντεο
(`chosen`). Η σελίδα στέλνει θέση και στο `seeking`, και το `showNewPosition` στέλνει `timeupdate` για να ανανεωθεί η μπάρα του YouTube όσο φορτώνει
(δεν επαληθεύτηκε εδώ με πραγματικό βίντεο).

### 70. Short από άλλη εφαρμογή και «πίσω» (v1.31.2)
Το πίσω φόρτωνε το προηγούμενο Short, που ξεκινά μόνο του, και το `WindowVisibilityGate` το άφηνε να ακούγεται πίσω από την άλλη εφαρμογή.
- `backToOtherApp`: από Short που άνοιξε με link, παύση και `moveTaskToBack`, χωρίς πλοήγηση. Μία φορά· μετά το πίσω είναι το κανονικό. Τα βίντεο
  (`/watch`) μικραίνουν όπως πάντα.
- `startsNothing`: αν δεν έπαιζε τίποτα με ήχο στο `onStop`, ό,τι ξεκινήσει η σελίδα παύεται, εκτός αν το ζητήσει ο χρήστης από την ειδοποίηση.

### 71. GIF στα σχόλια (v1.32.0)
Το «GIFs are not supported on this device» είναι του YouTube: στο m.youtube.com το `commentImageAttachmentViewModel` έρχεται χωρίς `image`, μόνο με
`externalImageId` και `unsupportedText`. Ο client `WEB` παίρνει για το ίδιο `continuation` και το `image` (animated webp στο `i.ytimg.com/c_exp`, με υπογραφή,
άρα δεν φτιάχνεται από το id), και η σελίδα ξέρει να το δείξει.
- `addGifs`/`fillGifs` (FeedScript): μόνο όταν μια απάντηση έχει GIF χωρίς εικόνα, δεύτερο αίτημα `next` ως `WEB` με το ίδιο token, χωρίς cookies και χωρίς
  το `user` του context, και συμπλήρωση πριν διαβάσει η σελίδα τη δική της απάντηση. Μέχρι 3 s· αλλιώς μένει το κείμενο του YouTube.
- Η απάντηση δεν λέει σε ποιο token ανήκει: κρατιούνται τα 4 τελευταία (`keepContinuation`, από το `JSON.stringify`) και η αντιστοίχιση γίνεται με `externalImageId`.
- Η σελίδα διαβάζει τα σχόλια με `Response.text()` και μετά `JSON.parse`, όχι με `json()`. Καλύπτονται και τα δύο.
- Επιβεβαιώθηκε στην πραγματική σελίδα (αποσυνδεδεμένος): 3 στα 3, με 0,2-0,3 s επιπλέον αναμονή. Η εικόνα φορτώνει όταν φτάσει στην οθόνη.

### 72. Αυτόματη πλήρης οθόνη: τέσσερις περιπτώσεις (v1.32.1)
Ο χρήστης ανέφερε «κάποιες φορές κόλπα», χωρίς λεπτομέρειες. Βρέθηκαν διαβάζοντας τον κώδικα, όχι από log:
- `onShowCustomView` όρθια, ως 1,5 s μετά το δικό μας άγγιγμα (`rotationTouchAt`): απορρίπτεται. Πριν έπαιρνε `SENSOR_LANDSCAPE` και έμενε στο πλάι.
- `document.fullscreenElement` στο `__mytubeArmFullscreen`: `wait` αντί για `skip`. Ρωτιέται μόνο όταν δεν υπάρχει `customView`, άρα η σελίδα ακόμα βγαίνει.
- Μετά από 3 γρήγορα αγγίγματα συνεχίζει κάθε 1,2 s μέχρι το `ROTATION_GIVE_UP_MS`, με τη σελίδα ορατή.
- `onVideoOpenedSideways`: νέο βίντεο με την οθόνη ήδη στο πλάι (δεν υπάρχει περιστροφή να το ξεκινήσει).
- Σκόπιμα όπως ήταν: αν μπήκε με το **κουμπί** από όρθια, το ίσιωμα του κινητού δεν βγάζει από την πλήρη οθόνη.
- Στήλη κεφαλαίων: το πάτημα δίπλα της καταναλώνεται (`FullscreenPanel.onTouchEvent`). Αλλιώς το κουμπί του YouTube θα την ξανάνοιγε.
- Όλα τα τεστ της σελίδας πέρασαν πριν την έκδοση (το `chapters` θέλει το πραγματικό YouTube, που κατά διαστήματα απαντά με HTML).

### 73. «Tap to unmute» και γύρισμα που αποτυγχάνει (v1.32.2)
- Το άγγιγμα του `sendTouchToPage` περνούσε από τον listener του `lastTouchAt` ως πάτημα του χρήστη στον player: το `restoreSound` σταματούσε και η σίγαση
  του YouTube αποθηκευόταν. Αναπαράχθηκε στο `mute.js`. Τώρα αγνοείται όσο ισχύει το `fullscreenArmedUntil`. Κλειδί `video_muted_4`, για να σβήσει η λάθος τιμή.
- `skip` δεν σταματά πια τις προσπάθειες (ως 10 s): μπορεί να αφορά το προηγούμενο βίντεο ή σελίδα. Χωρίς `setAutoLandscape` όσο ισχύει.
- `fullscreenElement` πάνω από 1,5 s χωρίς `customView`: `exitFullscreen()`. Όχι νωρίτερα, γιατί μπορεί η σελίδα μόλις να μπαίνει.
- Η απόρριψη στο `onShowCustomView` (72) γίνεται με `post`, όχι μέσα στην κλήση.
- Log: `sideways on a video/another page`, `waiting for video/button/leaving`, `held upright`, `turned back before fullscreen`. Χωρίς γραμμή `sideways` = το Android
  δεν γύρισε καθόλου την οθόνη.
- Ανοιχτό: ο χρήστης λέει ότι «πολλές φορές δεν στρίβει με την πρώτη». Οι αιτίες βρέθηκαν στον κώδικα, όχι σε log.

### 74. Έξοδος που ξαναέμπαινε αμέσως (v1.32.3)
- Log του χρήστη (έκδοση πριν τη v1.32.2): `free to turn` και αμέσως μετά `armed`, ξανά και ξανά. Το Android κρατά την τελευταία του απόφαση για το πλάι όσο το
  κινητό είναι ξαπλωτό ή γερτό, **ό,τι κι αν ζητά η εφαρμογή**. Άρα το `UNSPECIFIED` με «δεν είναι στο πλάι» (63) το ξαναγύριζε.
- Τώρα το `holdUpright` κρατά `PORTRAIT` μέχρι δύο βήματα: όχι στο πλάι (>40° μακριά, ή ξαπλωτό) για 200ms, **και μετά** ξανά στο πλάι (ως 30°) για 200ms.
  Όσο κρατιέται, η σελίδα είναι όρθια όπως θα ήταν έτσι κι αλλιώς.
- Log: `held upright` → `phone no longer sideways` → `free to turn`.

### 75. Δική μας απόφαση για το γύρισμα (v1.32.4)
- Log του χρήστη: μία μόνο γραμμή `sideways` και είσοδος σε 148ms, αλλά «δεν γύρισε με την πρώτη». Άρα την πρώτη φορά το ίδιο το Android δεν γύρισε την οθόνη.
- `phoneFollower` (`onResume`–`onPause`): στο πλάι ως 30° για 150ms → `SENSOR_LANDSCAPE`, μόνο σε οριζόντιο βίντεο στο `/watch`, όχι σε μπάρα, κανάλι ή χωρισμένη
  οθόνη, και μόνο με ανοιχτή την αυτόματη περιστροφή. Από εκεί και πέρα η γνωστή διαδρομή (33).
- Όρθιο ως 30° για 150ms → `leaveFullscreenIfActive`, δηλαδή `holdUpright` (74). Όχι όταν μπήκε με το κουμπί (`fullscreenFollowsRotation`).
- Μετά το `holdUpright`, το `backToSensor` γυρίζει αμέσως. Αλλού αποφασίζει το Android όπως πριν.
- Log: `phone turned sideways` / `phone turned upright`.

### 76. Γωνία από τη βαρύτητα (v1.32.5)
- «Άργησε πολύ να βγει», χωρίς γραμμή `phone turned upright` στο log. Δεν ξέρουμε αν ήταν το build 101. Ο `OrientationEventListener` απαντά «άγνωστο» με κλίση
  πάνω από ~63° προς τα πίσω, οπότε αντικαταστάθηκε από το `PhoneAngle` (αισθητήρας βαρύτητας, αλλιώς επιταχυνσιόμετρο): όρθιο ως ~78°, πλάι ως ~69°.
- Ένας αισθητήρας για όλα: `onPhoneMoved` (75) και `onPhoneTurned` (74, όσο `isHeldUpright`).
- Έξοδος: ως 40° από όρθιο, για 80ms. Είσοδος όπως πριν (30°, 150ms).
- Log: `Build N` στην αρχή, `phone turned upright in Nms` (από τότε που έφυγε από το πλάι), `turned upright by Android`.

### 77. Κινητό χωρίς μετρήσεις αισθητήρα (v1.32.6)
- Log του χρήστη στο build 102: `held upright`, `phone no longer sideways` (από το χρονόμετρο, όχι από μέτρηση), και ποτέ `free to turn`. Ούτε μία γραμμή
  `phone turned …` σε καμία έκδοση. Συμπέρασμα: η εφαρμογή δεν παίρνει μετρήσεις, ή παίρνει μηδενικά (κάποια κινητά, π.χ. GrapheneOS, έχουν άδεια
  «Αισθητήρες» ανά εφαρμογή). Εξηγεί και το κλείδωμα της ενότητας 63. Δεν έχει επιβεβαιωθεί στη συσκευή.
- Αν το Android αρνηθεί τον listener (`asksAndroid` false), συνεχίζει σαν να μην υπάρχει, χωρίς σφάλμα.
- `PhoneAngle.works`: έστω μία μη μηδενική μέτρηση. Αλλιώς ισχύει το `WindowManager.addProposedRotationListener` (Android 13+), που λέει την απόφαση του
  Android **και όσο η οθόνη κρατιέται όρθια**. Πριν το 13 χωρίς αισθητήρα: ελευθερώνεται μετά από 1 s, όπως παλιά.
- Χωρίς αισθητήρα το γύρισμα δεν γίνεται πιο γρήγορο από του Android.
- Log: `says sensor` / `says Android` / `says nobody`.

### 78. GIF στα σχόλια των Shorts (v1.32.7)
- Αναφορά του χρήστη με screenshot. Τα Shorts ζητούν τα σχόλια από το `browse`, όχι από το `next`, και το token έχει μέσα το όνομα
  `FEcomment_shorts_mweb_top_level`: με αυτό ούτε ο client `WEB` παίρνει τις εικόνες. Με `FEcomment_shorts_web_top_level` έρχονται.
- `desktopToken` (FeedScript) αλλάζει το όνομα και τα μήκη μέσα στο token (protobuf σε base64). Τα υπόλοιπα token μένουν ίδια. Το endpoint είναι το ίδιο με
  της απάντησης που συμπληρώνεται.

### 79. Παύση Short στα σχόλια (v1.33.0)
- Ζητήθηκε από τον χρήστη. `Prefs.pauseShortForComments`, προεπιλογή κλειστή. `pauseForComments` (FeedScript) στο `tick`, με τον selector `SHORT_COMMENTS`
  (όχι η περιγραφή).
- Δρα μόνο στο άνοιγμα και στο κλείσιμο: ό,τι κάνει ο χρήστης με το play/pause στο μεταξύ μένει. Συνεχίζει μόνο αν το σταματήσαμε εμείς και είναι το ίδιο Short.

### 80. Έξοδος με γύρισμα, όπως κι αν μπήκε (v1.33.1)
- Ο χρήστης: «γυρίζω την οθόνη και δεν βγαίνει». Log build 104: δύο `held upright` στη σειρά, άρα ξαναμπήκε σε πλήρη οθόνη όρθιο, χωρίς το δικό μας γύρισμα.
  Ο χρήστης λέει ότι **δεν** πάτησε το κουμπί. Η αιτία της εισόδου είναι άγνωστη. Τότε `fullscreenFollowsRotation=false` + `SENSOR_LANDSCAPE`: δεν βγαίνει με γύρισμα.
- Τώρα, μόλις το κινητό κρατηθεί στο πλάι (150ms), `fullscreenFollowsRotation = true`. Όχι σε κάθετα βίντεο (`SENSOR_PORTRAIT`).
- Log: `fullscreen while upright, Nms after our touch`. Εκκρεμεί να φανεί τι τη ξεκινά.

### 81. Η παύση στα σχόλια δεν έπιασε στο κινητό (v1.33.2)
- Αναφορά χρήστη (build 105). Δεν αναπαράγεται εδώ (τα βίντεο δεν παίζουν)· η αιτία είναι υπόθεση: ο player ξαναξεκινά μετά το σκέτο `video.pause()`.
- `pauseVideo`/`playVideo` του player, και νέα παύση αν ξεκινήσει (`playing`) εντός 3 s χωρίς άγγιγμα. Log `[pause]` με τη ρύθμιση και την κατάσταση του βίντεο.
- Αν ξαναεμφανιστεί: κοίτα πρώτα `setting=false` (η ρύθμιση είναι κλειστή από προεπιλογή).

### 82. Μετά τα σχόλια μένει σε παύση (v1.33.3)
- Απόφαση του χρήστη (αλλάζει το 79). Δεν συνεχίζει στο κλείσιμο. Για 3 s μετά το κλείσιμο, αν το ξεκινήσει η σελίδα χωρίς άγγιγμα, ξαναπαύει.

### 83. «video=paused» αλλά έπαιζε (v1.33.4)
- Log build 108: 4 στις 4 φορές `setting=true video=paused` στο άνοιγμα, ενώ ο χρήστης το έβλεπε να παίζει. Άγνωστο αν είναι στιγμιαία παύση της σελίδας ή
  λάθος στοιχείο `<video>`. Δεν αναπαράγεται εδώ.
- Καλύπτονται και τα δύο: `shortHold` όσο τα σχόλια είναι ανοιχτά (και 3 s μετά): κάθε `playing` από όποιο βίντεο παύεται, και έλεγχος όλων των `<video>` στο
  άνοιγμα και στα 0,4/1,2/2,5 s. Τελειώνει με πάτημα **έξω** από το panel, με αλλαγή Short, ή με play από την ειδοποίηση.
- Log: `comments open, setting= videos= playing=`, `started|found playing|playing at the opening after Nms, paused`.

### 84. «Tap to unmute»: η αιτία (v1.33.5)
- Από τον κώδικα του player (`e03ac44d`): κρατά ως 4 `<video>` που φτιάχτηκαν μέσα σε click **της σελίδας του** (`De`, listener στο `window`). Αν δεν υπάρχει κανένα
  όταν φορτώνει βίντεο, ξεκινά σε σίγαση και δείχνει `.ytp-unmute`.
- Δική μας αιτία, από τη v1.29.0: το βίντεο επιλέγεται στο `browsePage` και φορτώνει στο κύριο WebView, χωρίς click εκεί. Το ίδιο με link άλλης εφαρμογής.
  Εμείς κάναμε `video.muted=false`, αλλά ο player νόμιζε ότι είναι σε σίγαση: ήχος, μικρή διακοπή, και το κουμπί.
- `window.addEventListener` τυλιγμένο: αναγνωρίζει τον listener από το κείμενό του (`"VIDEO"` και `.load()`), τον καλεί αμέσως, και ξανά σε `loadstart` και `tick`.
- Δίχτυ αν αλλάξει ο player: `pressUnmuteButton`, με log `[sound] started muted, unlock=found|missing`.
- Επιβεβαιώθηκε με τον πραγματικό κώδικα του player (`base.js`) σε τοπική σελίδα: χωρίς click `isMutedByMutedAutoplay()=true` και κουμπί, με click όχι. Με το
  build 109 σίγαση, με τη v1.33.5 ήχος. Τα τεστ στο ζωντανό YouTube πέρασαν μετά την έκδοση, μαζί με τη v1.33.6.
- Λάθος υποθέσεις ως εδώ: αποθηκευμένη σίγαση (73), «Γρήγορη εκκίνηση», `ytm-muted-autoplay-overlay` (αυτό είναι για embeds).

### 85. Το «πίσω» δεν ανοίγει τη μπάρα (v1.33.5)
- Απόφαση του χρήστη, αλλάζει το «όπως στο stock» της v1.29.0: πίσω από βίντεο = `goBackFromPlayer` (ή `closeVideo` αν από κάτω είναι η λίστα). Πρώτα κλείνουν
  μενού/σχόλια (`__mytubeBack`). Η ουρά μένει, χωρίς να φαίνεται μπάρα.
- `videoFromOutsideAt` (πριν `shortFromOutsideAt`, 70): ισχύει πια και για `/watch`.

### 86. Πεδίο απάντησης (v1.33.6)
- Το YouTube παίρνει μετά από λίγο την εστίαση από το πεδίο (άγνωστο ποιο στοιχείο· γράφεται στο log ως `[reply] focus taken by`) και το πληκτρολόγιο κλείνει. Στο
  `focusout` χωρίς άγγιγμα αλλού τα τελευταία 0,8 s, η εστίαση και το πληκτρολόγιο επανέρχονται, ως 5 φορές χωρίς πληκτρολόγηση ανάμεσα.
- Το πεδίο του m.youtube.com είναι κενό, χωρίς το @όνομα. Σε απάντηση σε απάντηση μπαίνει από εμάς (`mentionAuthor`), με `input` event για να το μάθει η σελίδα.
- Το @όνομα δεν λέει σε **ποιο** σχόλιο του ίδιου ανθρώπου. Για τις δικές του απαντήσεις κρατιέται στο `localStorage` (`mytube-own-replies`, ως 100, με συγγραφέα και
  κείμενο γιατί δεν υπάρχουν id στο DOM) και υπερισχύει στο `arrangeReplies`. Ισχύει μόνο σε αυτή την εφαρμογή· πού το βάζει το YouTube για τους άλλους δεν το ξέρουμε.

### 87. Share = αντιγραφή (v1.34.0)
- Ζητήθηκε από τον χρήστη. Capture listener στο `click`: κουμπί με ετικέτα Share/Κοινοποίηση στις μπάρες ενεργειών, ή γραμμή «Share» στο μενού κάρτας (`cardAddress`).
  Το μενού του YouTube δεν ανοίγει καθόλου. `copyLink` (WebAppInterface) μόνο για `youtu.be`/`youtube.com`. Αν αποτύχει, μένει το μενού του YouTube.
- Σύνδεσμος χωρίς `si`: `youtu.be/ID` ή `youtube.com/shorts/ID`.
- Κανάλια και playlists μένουν ως έχουν. Αν αλλάξει η ετικέτα (άλλη γλώσσα), ανοίγει απλώς το μενού του YouTube.

### 88. Το πληκτρολόγιο αναβόσβηνε (v1.34.1)
- Log build 112: `[reply] focus taken by BODY…` συνεχώς σε Shorts. Η επαναφορά της v1.33.6 δούλευε, αλλά εκ των υστέρων: το πληκτρολόγιο έκλεινε και άνοιγε.
- Τώρα `HTMLElement.prototype.blur` και `focus` αρνούνται όσο γράφεται σχόλιο και δεν έχει αγγιχτεί κάτι άλλο. Η επαναφορά μένει ως δίχτυ.
- Η αιτία στο YouTube δεν εντοπίστηκε με βεβαιότητα (πιθανό `iza`/`_.Iq`: `activeElement.blur()` + `focus()`). Log: `blur refused`, `focus on … refused`,
  ή `focus lost, connected= shown= inert=` με τη στοίβα. Αν εμφανίζεται το τρίτο, δεν είναι blur/focus: κοίτα `inert` ή μετακίνηση του στοιχείου.

### 89. Κορυφαία / Νεότερα (v1.35.0)
- Ζητήθηκε από τον χρήστη: toggle χωρίς επιπλέον ύψος, άρα μέσα στην επικεφαλίδα των σχολίων, πριν το ✕. Κάθε βίντεο ξεκινά στα Κορυφαία.
- Η κινητή σελίδα δεν έχει ταξινόμηση. Το token της πρώτης σελίδας σχολίων έχει τη σειρά (`22 0b <videoId> 30 00|01`· στα Shorts ένα base64 πιο μέσα, `qgM…`).
  Η απάντησή του είναι `reloadContinuationItemsCommand`, που αντικαθιστά τη λίστα.
- Το κλείσιμο/άνοιγμα δεν ξαναζητά σχόλια. Έτσι στο πάτημα φέρνουμε στην οθόνη το «load more» και στο `JSON.stringify` αλλάζουμε το token του, σε κάθε εγγραφή του
  ίδιου αιτήματος (`sortPending.from`). Χωρίς «load more» (λίγα σχόλια, ή στο τέλος) το toggle δεν φαίνεται. Αν δεν έρθει τίποτα σε 6 s, μένει όπως ήταν, log `[sort]`.
- **Ανεπιβεβαίωτο στη ζωντανή σελίδα** κατά την έκδοση: επιστροφή στα Κορυφαία σε `/watch` (τα Νεότερα και τα Shorts δοκιμάστηκαν).
