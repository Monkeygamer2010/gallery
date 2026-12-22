# PhoneAgent phase log

One entry per phase: what changed, the Android concepts involved, an on-device checklist,
measurements, open questions and the proposed next step. Newest phase at the bottom.

---

## Phase 0: fork hygiene, privacy contract, CI, audit (2026-10-15)

Branch: `claude/phone-agent-ik31nz` (the cloud session's push access is pinned to this name; CI
triggers on `claude/phone-agent**`, so it covers both).

### What changed

| Commit | Summary |
|---|---|
| Privacy contract | Firebase (Analytics, FCM), ML Kit/AICore, Play services TFLite, oss-licenses, scheduled notifications and the feedback key removed. `firebaseAnalytics` is a no-op stub. MediaPipe's usage-stats uploader replaced by `:telemetry-stub`. Static licenses screen. Manifest: no cleartext, no backup or device transfer, WebView metrics and Safe Browsing off. |
| Privacy guard plugin | `./gradlew :app:privacyGuard`: dependency/plugin ban, license report, stale-license-list check, bytecode check that the telemetry stub covers every MediaPipe reference. |
| Offline model list | Bundled snapshot of upstream `model_allowlists/1_0_20.json`; GitHub contacted only by Settings > Refresh model list. |
| Rename | applicationId `io.github.monkeygamer2010.phoneagent`, label/title "PhoneAgent", placeholder icon, NOTICE, `ci` build type with env-based signing. |
| CI | `build-apk.yml` (guard, unit tests, ci APK, rolling `phoneagent-ci` pre-release); upstream workflows made manual-only. |
| Docs | CLAUDE.md, DECISIONS.md, SECURITY.md, NETWORK.md, this log, README header. |

### Android concepts in this phase

- **Transitive dependencies.** A library brings its own dependencies along. Upstream's
  `SkillManager` used `androidx.documentfile` without declaring it; it only compiled because
  Firebase pulled it in. Removing Firebase broke the build until we declared it. Gradle's
  `exclude(group = ...)` removes a transitive dependency for one configuration or for all.
- **Manifest merging.** Your `AndroidManifest.xml` is only part of the final one: every library
  contributes permissions, services, receivers and providers. That's how upstream ended up
  declaring `AD_ID`, AdServices attribution and `READ_PHONE_STATE` without asking for them.
  `tools:node="remove"` deletes an entry a library adds (we use it for WorkManager's
  `RECEIVE_BOOT_COMPLETED`). Check the result in
  `app/build/intermediates/merged_manifests/<variant>/.../AndroidManifest.xml`.
- **Lazy class linking.** Android's runtime (ART) resolves a referenced class or method the
  first time code runs, not at install. A missing class is a crash in the middle of a tile, not
  a build error. That's why the telemetry stub can work at all (same class names, so MediaPipe
  links against ours), and why we added a bytecode check to catch gaps at build time.
- **applicationId vs. package.** The applicationId is the app's identity on the device (installs,
  updates, data folder). The Kotlin package (`com.google.ai.edge.gallery`) and the Gradle
  `namespace` are code organisation and stay as upstream, which keeps merges easy.
- **Build types and signing.** Android only installs an update if it is signed with the same key
  as the installed app. Each machine has its own debug key, so a CI debug-signed APK can't update
  a locally built one (and vice versa). The `.dev` suffix makes the CI build a separate app, and
  CI caches its debug key so CI builds update each other.
- **Backup vs. device transfer.** On Android 12+, `allowBackup="false"` stops cloud backup but
  not device-to-device migration; `dataExtractionRules` controls both.
- **WorkManager.** It stores scheduled work in its own database and normally reschedules it after
  a reboot (hence its boot permission). Upstream's model downloads run on WorkManager, which is why
  an interrupted download resumes on the next start.

### Audit results

Dependencies (release runtime classpath): 368 modules before, 303 after. All 303 have a license
in their POM: Apache-2.0 285, MIT 12, BSD-2-Clause 4, BSD-3-Clause 2 (protobuf), BSD 1
(camera-core), and `checker-compat-qual` dual GPL-2.0-with-Classpath-Exception / MIT (MIT
applies). Full list: `app/src/main/assets/phoneagent/third_party_licenses.tsv`, also printed by
the guard in CI.

Found and removed or neutralised:

| Item | Where | What it did |
|---|---|---|
| Firebase Analytics + AppMeasurement | app deps | usage analytics, advertising-ID access |
| Firebase Cloud Messaging | `GalleryFcmMessagingService` | push messages; its `deeplink` extra let any app open any URL |
| Firebase Installations | transitive | install ID registration |
| ML Kit GenAI / AICore | `runtime/aicore` | Play-services-based runtime, proactive model download at startup |
| Play services TFLite (java, gpu, support) | app deps | unused by any code |
| Play services oss-licenses + plugin | Settings | proprietary license viewer |
| **MediaPipe usage stats** | `tasks-core` → datatransport | Clearcut upload (`COREML_ON_DEVICE_SOLUTIONS`) on each MediaPipe task start |
| Startup model-list fetch | `ModelManagerViewModel` | GitHub request on every launch |
| Scheduled notifications + boot receiver | `notifications/` | AlarmManager jobs, start at boot |
| `FEEDBACK_API_KEY` | build config | unused leftover |

Network call sites that remain are all owner-initiated; see `docs/NETWORK.md`. LiteRT-LM has no
network code (no Java networking classes, no socket imports in `liblitertlm_jni.so`).
`libicing.so` (MediaPipe retrieval) is a local search index.

### Measurements

| | Before (upstream) | After |
|---|---|---|
| Debug APK size | 265.2 MB | 252.9 MB |
| `ci` APK size (release-like, not minified) | n/a | 226.4 MB |
| Release runtime modules | 368 | 303 |
| Merged manifest: permissions | 26 | 15 |
| Services / receivers / providers / activities | 13 / 9 / 4 / 9 | 4 / 4 / 2 / 5 |
| Firebase / Play services / ML Kit classes in dex | many | 0 |
| Unit tests | 0 | 7 (licenses parser, bundled list, model-list snapshot, stub) |
| `privacyGuard` run time (warm) | n/a | about 1.5 min |

Most of the APK is native code (LiteRT-LM, MediaPipe) for four ABIs; Phase 6 can limit it to
arm64-v8a and enable R8.

### On-device checklist (Galaxy S25+)

Install the CI build (`PhoneAgent-ci.apk` from the `phoneagent-ci` pre-release once the workflow
has run) or a local `assembleDebug`. Report each item as pass/fail plus notes.

1. Launcher shows **PhoneAgent** with the teal phone icon; the home title reads "Phone Agent".
   Upstream's first-run terms dialog still appears (open question 1).
2. **Privacy, startup and idle:** follow `docs/NETWORK.md` > Option A (PCAPdroid). Expected: zero
   connections from PhoneAgent during 2 min on the home screen plus 15 min idle.
3. Settings: no analytics switch. "Model list" says "Using the list bundled with this app
   (1.0.20)". "View licenses" opens the offline list (303 libraries) and the Apache text.
4. LLM Chat lists Gemma-4-E4B-it and Gemma-4-E2B-it.
5. Download **Gemma-4-E4B-it** (3.66 GB, Wi-Fi) **without** a Hugging Face login. Does it start
   and finish? If it asks for a login, note the message (fallback: model import). With PCAPdroid
   on, only Hugging Face hosts should appear.
6. Chat with E4B on GPU: one short prompt. Note time to first token if shown. This checks
   LiteRT-LM still works after the removals.
7. Settings > **Refresh model list**: expect "Downloaded 11 models..." and exactly one connection
   to `raw.githubusercontent.com`. Then **Use bundled list**.
8. **MediaPipe tiles (stub check)**, each with PCAPdroid running. Expected: no crash, and no
   connections except the model downloads you start (no `firebaselogging`, `play.googleapis.com`):
   1. **Scrapbook**: download "Magic touch" (30 MB), open a photo, tap a subject to cut it out.
   2. **Smart Album**: download EmbeddingGemma-2 (485 MB), index the sample or your photos,
      search for something. The optional sample photos come from `dl.google.com` (expected).
   3. **Video Moment Finder**: add a short video, run a search.
   If any tile crashes, send only the crash text (`adb logcat -b crash -d`, or the text of the
   crash dialog) and we hide that tile in a follow-up. Don't send a full bug report: it includes
   the whole log, which in Phase 0 builds could hold past prompts.
9. Agent Chat: the "schedule a reminder" chip and the `schedule-notification` skill are gone.
10. Optional: after a reboot, Settings > Apps > PhoneAgent > Battery shows no background use.

### Open questions

1. Upstream shows Google's app terms of service on first launch and links the Gemma terms. Keep
   them for now and decide in Phase 6, or remove the first-run ToS dialog now?
2. Assumptions to confirm or change (details in `docs/DECISIONS.md`): applicationId
   `io.github.monkeygamer2010.phoneagent`; interrupted downloads still auto-resume at start;
   refreshed model list applies after a restart.
3. Couldn't verify here that Gemma 4 downloads without a Hugging Face login (this sandbox blocks
   `huggingface.co`). Checklist item 5 settles it.

### Next step

Phase 1, feasibility spike without a model: the AccessibilityService, a "Screen Inspector" (5 s
delay, then dump the compact tree of the foreground app plus a token estimate), tap/type/scroll
tests, the Firefox private-tab checklist (ACTION_VIEW with "open links in a private tab",
`org.mozilla.fenix.OPEN_PRIVATE_TAB`, UI driving), launching Firefox from the service, and unit
tests for the tree serializer and id mapping. Then stop for your results.

---

## Phase 0.1: privacy fixes from the Phase 0 audit (2026-10-18)

An independent audit of Phase 0 against the privacy contract found upstream behaviour that sent
data off the phone, or could, without an obvious owner action. This phase fixes the items the
owner chose, then a read-only pass over four more areas (tool authorization, other entry points,
native logging, OS-level capture) and fixes what it confirmed. `docs/NETWORK.md` is rewritten.

### What changed

| Commit | Summary |
|---|---|
| Model list refresh | The ci build asked GitHub for `1_0_20-ci.json`; the build-type suffix is now dropped (unit test). |
| Downloads | No resume at app start: a **Resume download** button instead, which keeps your choice about extra files. Download work needs a network, and work queued by an earlier process is not run by the system scheduler. The Hugging Face token goes only to `https://huggingface.co` (unit test). The login service (which binds Firefox's Custom Tabs) is created only when a login starts; login shows a message because it isn't configured. |
| Remote images | Markdown images become links (unit test); the image loader refuses `http(s)`. |
| Photo library | No Geocoder: raw coordinates. |
| Dictation | Only the on-device recognizer, with "prefer offline"; the mic button is hidden without one. |
| Skill WebViews | Serve only skill files; per-skill **Allow network** switch, off by default; CSP, `blockNetworkLoads`, no WebRTC, no service-worker network; script and page names checked (unit test); built-in skills validate their URL parameters; camera/mic requests denied; community-skills page hidden. |
| MCP | Only enabled servers, only while Agent Chat is visible; streams closed on leave and in the background; removing a server deletes its auth header. |
| Confirmations | Calendar, contacts, email/SMS, maps, network-enabled skills and MCP calls ask **Allow once** every time (unit test). |
| Secrets | Password fields for skill secrets, MCP header values and the HF token; Settings no longer shows a token prefix. |
| App links | Upstream's exported `com.google.ai.edge.gallery://` filter removed; links are accepted only through a non-exported alias. |
| Log stripping | Bytecode transform removes `Log.v/d/i` from the app and all libraries in release and ci builds. |
| Guard | Rules are constants; disabling a check stops the build; more forbidden groups; file dependencies fail; new `check<Variant>Apk` on every assemble; CI requires both pass reports. EmojiCompat's startup initializer removed. |
| Gap pass | Intents run only while an enabled skill offers them (unit test); skill secrets keyed by the running skill; LiteRT-LM native logs limited to errors in release/ci; content capture, autofill, keyboard learning and Recents screenshots opted out. |
| Docs | NETWORK.md rewritten, SECURITY.md and DECISIONS.md updated, this entry. |

### Android concepts in this phase

- **WorkManager and JobScheduler.** WorkManager saves queued work in its own database and hands
  it to the system's JobScheduler, which can start the app in the background to run it, even
  after the app was closed. The fork tags download work with an id that is new in every process,
  so work left over from an earlier run fails immediately instead of downloading.
- **Exported components.** An activity marked `exported="true"` can be started by any app with an
  explicit intent, whatever its intent filters say. Filters only decide which implicit intents
  (for example a tapped link) reach it. That is why removing the deep-link filter was not enough,
  and why links now go through a non-exported `activity-alias`: when an alias starts the
  activity, `intent.component` names the alias, which only this app can use.
- **WebView request hooks.** `shouldInterceptRequest` sees most loads, but not WebSockets, WebRTC
  or service workers. The sandbox therefore layers a Content-Security-Policy (enforced by the
  page itself), `blockNetworkLoads`, a document-start script that removes WebRTC, and
  service-worker settings.
- **`WebViewAssetLoader`.** It serves app files under a fake `https://appassets.androidplatform.net`
  origin, so pages get normal web security without `file://`. Whatever folder you mount is
  readable by every page on that origin, hence mounting only `files/skills`.
- **AGP bytecode instrumentation.** `AsmClassVisitorFactory` rewrites compiled classes (including
  libraries) before dexing. Each `Log.d(...)` call becomes "drop the arguments, push 0", which
  keeps the bytecode valid without R8.
- **Activity-level privacy switches.** `ContentCaptureManager`, `importantForAutofill`,
  `setRecentsScreenshotEnabled` and the keyboard flag `IME_FLAG_NO_PERSONALIZED_LEARNING` control
  what the system, autofill services and keyboards get to see. Compose sets editor flags through
  `InterceptPlatformTextInput`.

### Measurements

| | Phase 0 | Phase 0.1 |
|---|---|---|
| `ci` APK size | 226.4 MB | 226.4 MB |
| Classes in the ci dex files | 54,500 (approx.) | 54,517 |
| `Log.v/d/i` call sites in the ci APK | present (app and libraries) | 0 |
| Native libraries importing socket/DNS functions | 0 | 0 (now checked on every build) |
| Merged manifest (ci): permissions; services / receivers / providers / activities | 15; 4 / 4 / 2 / 3 | 15; 4 / 4 / 2 / 3, plus 1 non-exported alias |
| Unit tests | 12 | 20 |
| `assembleCi` incl. APK check (incremental) | n/a | 4 min 14 s on the cloud VM |

### On-device checklist (Galaxy S25+)

Install the CI build (`PhoneAgent-ci.apk` from the `phoneagent-ci` pre-release). Report each item
as pass/fail plus notes. Items marked (re-check) repeat Phase 0 items with the corrected
expectation.

1. **Privacy, startup and idle (re-check):** `docs/NETWORK.md` > Option A, now capturing all apps.
   Expected: zero PhoneAgent connections in 2 min on the home screen plus 15 min idle, and nothing
   from Google Play services or Firefox at the moment you open PhoneAgent.
2. Settings > Model list reads "(1.0.20)". **Refresh model list**: expect "Downloaded 11
   models..." and one connection to `raw.githubusercontent.com`. Then **Use bundled list**.
   (re-check: this failed in the Phase 0 ci build.)
3. Settings > Hugging Face token: shows "Saved (hidden)" after pasting a token; the field is
   masked and the keyboard shows no suggestions.
4. **Resume:** start a model download, then force-stop the app mid-way. Reopen: nothing downloads
   by itself (PCAPdroid quiet), and the model shows **Resume download** with "(paused)". Tap it:
   the download continues from where it stopped.
5. With PCAPdroid on, download a model with a token saved: the token-bearing connections go only
   to Hugging Face hosts (TLS hides headers; just check no Google host is contacted for a
   Hugging Face model).
6. A chat reply containing an image (ask: "Reply with exactly: ![cat](https://example.com/cat.png)")
   shows a link "cat", not an image, and PCAPdroid shows no `example.com` connection.
7. Smart Album: open a photo with location: coordinates like "48.1351, 11.5820", no place name.
8. Hold-to-dictate: if the mic button shows, dictation works with airplane mode on. If the phone
   has no on-device recognizer, the button is hidden and text input works.
9. **Agent Chat skills:**
   1. Skill manager: every skill shows **Allow network**, off.
   2. Ask "What does Wikipedia say about Munich?": the skill fails, the reply says network is off
      for `query-wikipedia`, and PCAPdroid shows no `wikipedia.org`.
   3. Turn **Allow network** on for `query-wikipedia`, ask again: an **Allow once** dialog appears
      first; after allowing, the answer arrives and PCAPdroid shows `en.wikipedia.org`.
   4. `interactive-map` with network off: no map, and the reply says why. `mood-tracker`: log a
      mood, open the dashboard (works offline; the chart and font may be missing).
   5. Turn on the `send-email` skill (off by default) and ask the model to send an email: an
      **Allow once** dialog shows the parameters; **Don't allow** stops it. Turn the skill off
      and ask again: the model is told no enabled skill offers it.
   6. Add skill: there is no "View community skills" option.
10. **MCP** (only if you use one): disabled servers are never contacted; leaving Agent Chat or
    pressing Home closes the connection (PCAPdroid shows it ending); every tool call asks.
11. **Mobile Actions:** "create a contact for Alex 555 0100", "email bob@example.com hello", "show
    the Eiffel Tower on the map", "add a meeting tomorrow at 10": each asks first; flashlight
    does not.
12. **Links from other apps** (needs adb): `adb shell am start -n
    io.github.monkeygamer2010.phoneagent.dev/com.google.ai.edge.gallery.MainActivity -d
    "com.google.ai.edge.gallery://llm_chat"` opens PhoneAgent's home screen, never the chat.
    `adb shell am start -a android.intent.action.VIEW -d "com.google.ai.edge.gallery://llm_chat"`
    finds no app. A download that finishes while the app is in the background still posts a
    notification that opens the model.
13. **OS capture:** open Recents: PhoneAgent shows a blank card, not a screenshot. Typing a
    prompt does not add new words to the keyboard's suggestions later (best-effort; depends on
    the keyboard).
14. **MediaPipe tiles (re-check of Phase 0 item 8):** Scrapbook, Smart Album, Video Moment Finder
    open and work, with no connections except the model downloads you start. If a tile crashes,
    send only `adb logcat -b crash -d`.
15. Tiny Garden: the game loads and plays offline.

### Open questions

None new. Assumptions made in this phase are listed in `docs/DECISIONS.md` under Phase 0.1; the
ones most worth a look: camera and microphone stay denied for all skill pages (no per-skill
switch yet), MCP connections also close when the app goes to the background, and Safe Browsing
stays off for skill pages that you allow onto the network.

### Next step

Phase 1, feasibility spike without a model (unchanged from Phase 0): the AccessibilityService,
the Screen Inspector, tap/type/scroll tests, the Firefox private-tab checklist and unit tests for
the tree serializer and id mapping. Waiting for the owner's OK.


---

## Phase 1: feasibility spike, no model (2026-10-19)

Goal: find out whether PhoneAgent can read and drive Firefox (and launch apps) through an
AccessibilityService well enough for Phase 2, before any model is involved. Owner's answers to
the Phase 0.1 questions are recorded in `docs/DECISIONS.md`.

### What changed

| Commit | Summary |
|---|---|
| Screen serializer | Plain-Kotlin copy of the accessibility tree and the reader that turns it into `[id] role "label" state` lines: visible nodes only, de-duplicated, password values never shown, about 800 estimated tokens at most, header with app, URL, private mode, keyboard and scroll. Ids map back to nodes; a tap or type checks that the id still means the same element. 17 unit tests. |
| Firefox reader | Toolbar address (by view id, else URL-like toolbar text), private-mode evidence from the browser's own UI only (never page content), `https://`-only URLs. 6 unit tests. |
| Accessibility service | Reads the app in front and taps (node click, then gesture), types (set-text, then paste, then Enter), scrolls (node action, then swipe), presses Back, opens Firefox (ACTION_VIEW or `OPEN_PRIVATE_TAB`) and launches it from the background or via Home + icon. Acts only when you start a test; never on PhoneAgent or Settings. |
| Spike screen | Settings > **Open spike tools**: setup status, **Inspect in 5 s**, act on an id, Firefox tests with public test pages, results with **Copy** (memory only, never saved). |
| Guard | The APK check allows the accessibility service (only the system can bind it). |
| Docs | This entry, DECISIONS.md, SECURITY.md, NETWORK.md. |

### Android concepts in this phase

- **AccessibilityService.** The system binds it after you switch it on in Settings; it then gets
  window content as a tree of `AccessibilityNodeInfo` (text, description, role, state, bounds)
  and can call actions on nodes (`ACTION_CLICK`, `ACTION_SET_TEXT`, scroll) or inject gestures.
  What it may do is declared in an XML file: we ask for window content, view ids, the list of
  windows and gestures; not screenshots, not key events, and we don't claim to be an
  accessibility tool.
- **Restricted settings (Android 13+).** For apps installed from a file rather than a store,
  Android blocks the accessibility switch until you allow it in the app's info page. It exists
  because malware uses accessibility to take over phones.
- **Background activity starts.** Since Android 10 an app in the background can't open screens.
  An app whose accessibility service is bound by the system is exempt, which is how the service
  opens Firefox and brings PhoneAgent back while another app is in front.
- **Package visibility (Android 11+).** Apps only see the other apps they declare in `<queries>`.
  PhoneAgent declares the Firefox packages and "who opens https links", nothing more.
- **Node actions vs. gestures.** A node click works regardless of where the element is on screen
  and doesn't move a visible finger; a gesture needs coordinates and fails if something covers
  the element. That's why gestures are only the fallback.

### Measurements (cloud VM)

| | Phase 0.1 | Phase 1 |
|---|---|---|
| `ci` APK size | 226.4 MB | 226.6 MB |
| Unit tests | 20 | 43 (serializer 12, id mapping 5, Firefox reader 6) |
| New permissions | | none (the service is bound with `BIND_ACCESSIBILITY_SERVICE`) |

On-device numbers (node count, read time, token estimate per page) come from your results.

### On-device checklist (Galaxy S25+, One UI 9 / Android 17)

Install the CI build (`PhoneAgent-ci.apk` from the `phoneagent-ci` pre-release; it installs as
a separate app next to older debug builds). Only public test pages are used, all in a Firefox
**private** tab:

- Wikipedia: `https://en.wikipedia.org/wiki/Munich`
- DuckDuckGo search: `https://duckduckgo.com/?q=munich`
- Simple public form: `https://httpbin.org/forms/post`

For each test, tap **Copy** on its result card and paste the text into your reply (it only
contains these public pages). Report pass/fail and anything odd.

**A. One-time setup**
1. Default browser: Settings > Apps > Choose default apps > Browser app > **Firefox**.
2. Firefox: ⋮ > Settings > Private browsing > turn on **Open links in a private tab**. Leave
   "Allow screenshots in private browsing" as it is and note its state.
3. uBlock Origin in private tabs: Firefox ⋮ > Extensions > uBlock Origin > turn on **Run in
   private browsing** (wording may be "Allow in private browsing").
4. Turn on the service, part 1: Settings > Accessibility > **Installed apps** > **PhoneAgent** >
   turn the switch on. One UI shows a "Restricted setting" dialog: tap **OK**.
5. Allow restricted settings: Settings > Apps > **PhoneAgent** (the one with package ending
   `.dev`) > ⋮ (top right) > **Allow restricted settings** > confirm with your PIN or
   fingerprint.
6. Turn on the service, part 2: Settings > Accessibility > Installed apps > PhoneAgent > switch
   on > **Allow**. If Android says Advanced Protection blocks it, stop and tell me (we don't
   work around it).
7. Battery: Settings > Apps > PhoneAgent > Battery > **Unrestricted**. Also, if listed:
   Settings > Battery > Background usage limits > Never auto sleeping apps > + > PhoneAgent.
8. Open PhoneAgent > Settings (gear) > **Open spike tools**. Setup must show ✓ for the service
   (connected), battery unrestricted, Firefox installed and Firefox as default browser.
   Report the Firefox version shown.

**B. Private tab and address (pass: private tab opens and is reliably detectable, URL readable)**
1. Pick **Wikipedia**, tap **Open private (OPEN_PRIVATE_TAB)**. Expect: Firefox opens the page in
   a private tab; the result shows `Address: en.wikipedia.org/...` and `Private tab: yes` with
   evidence. Report what Firefox actually did (private tab? normal tab? home screen only?).
2. Tap **Open (ACTION_VIEW)** with the same page. With "Open links in a private tab" on, expect a
   private tab again. Then turn that Firefox setting off, repeat, and expect `Private tab: no
   evidence`. Turn it back on afterwards.
3. Reliability: in Firefox switch by hand between a normal tab and a private tab, three times
   each, and use **Inspect in 5 s** each time. Private-tab reads must show evidence; normal-tab
   reads must show none. Copy one of each with **Copy with details**.

**C. Reading (pass: page text and links visible; typical viewport about 800 tokens or less)**
1. Wikipedia page in the private tab: **Inspect in 5 s**. Expect the article heading, paragraph
   text and links (`link "..."`), and in Stats the tokens for the whole viewport. Repeat after
   scrolling once by hand.
2. Do the same on the DuckDuckGo results and on the form page. Report the "whole viewport"
   token number and the read time for each.

**D. Acting (pass: link tap, typing and scrolling work)**
1. Link tap: on Wikipedia, take a link id from the last inspection, type it into **Element id**
   and tap **Tap**. Expect "Tapped with a node click" and an After read with the new address.
2. Typing: on DuckDuckGo, inspect, find the search `input`, enter its id and the text `Firefox
   private browsing`, keep **Press Enter** on, tap **Type**. Expect the results page for the new
   search (address contains `q=Firefox`).
3. Scrolling: on the results page, **Scroll down**, then **Scroll up**. Expect "Scrolled with a
   node action" (or the swipe fallback) and different elements in the After read.
4. Form: on the form page, type a name into "Customer name", tap a pizza size radio button and
   a topping checkbox. Don't submit. The After reads show the value and `checked`.
5. Password redaction: open `https://en.wikipedia.org/w/index.php?title=Special:UserLogin`, type
   a few made-up characters into the password field by hand (not a real password), then
   **Inspect**. The password field shows as `input "Password" password` without the
   characters, also in **Show details**.
6. Stale id: inspect, then change the page by hand (open another link) and tap **Tap** with an
   old id. Expect "The screen changed ... Nothing done."
7. **Back**: expect Firefox to go back one page.

**E. Launches (pass: launches work)**
1. Close Firefox (swipe it away in Recents). **Launch from service**: Firefox opens while
   PhoneAgent is in the background, then PhoneAgent comes back with an After read.
2. Put the Firefox icon on your first home screen page. **Launch via Home + icon**: the phone
   goes Home, the Firefox icon is tapped, Firefox opens.
3. With "Come back here after each test" on, every test should end back in the spike screen.

**F. uBlock Origin in the private tab (pass: uBO active there)**
1. In the private tab on the DuckDuckGo results, open Firefox ⋮ > Extensions > uBlock Origin.
   Expect uBO's panel with the big power button on and a blocked-request count. Report the
   count.

**G. Privacy checks**
1. Repeat the PCAPdroid startup/idle check from `docs/NETWORK.md` (pending from Phase 0.1).
   While doing the tests above, PhoneAgent itself should make no connections; all page traffic
   belongs to Firefox.
2. The results disappear when you tap **Clear** or force-stop PhoneAgent; nothing is in the
   app's storage (Settings > Apps > PhoneAgent > Storage stays the same after a run).

### Open questions

None new. Phase 1 assumptions are in `docs/DECISIONS.md` under Phase 1.

### Next step

Wait for your Phase 1 results. If the spike passes: Phase 2 (task, E4B, core tools, loop,
foreground service, Quick Settings tile, read-only web tasks). If Firefox can't be driven
reliably (for example private tabs can't be opened or detected), we discuss Phase 5's fallback.

### Results (owner, 2026-10-20: Galaxy S25+, One UI 9 / Android 17, Firefox 158.0)

Accepted. Parts A to F passed. Part G: PCAPdroid (all apps, about 4 minutes covering startup and
the Firefox tests) showed zero PhoneAgent connections; the 15-minute idle check moves to the
Phase 2 build.

| Screen | Elements | Tokens (estimate) | Read time |
|---|---|---|---|
| One UI home screen | 27 | about 215 | 74 ms |
| Firefox private home page | 7 to 8 | about 102 to 104 | 16 to 27 ms |

`OPEN_PRIVATE_TAB` opened private tabs, and private mode was detected from Firefox's own controls
(`private.browsing.homepage.button`). On the blank private home page the address reads "not
found", as expected.

## Phase 2: Phone Agent task, read-only web tasks (2026-10-20)

Goal: the first end-to-end agent. You type a task; Gemma 4 E4B, on the phone, reads Firefox
private tabs and taps, types and scrolls until it can answer. Acceptance: 5 scripted
search-and-summarize tasks, at least 3 succeed, with success rate, per-step latency, cold-start
load time and memory recorded here.

### What changed

| Commit | Summary |
|---|---|
| Agent logic | The 11 tools as declared to the model, parsing of tool calls, the policy every call passes, the per-step prompt and the loop guard. 25 unit tests. |
| Phone Agent | The task (E4B default, E2B with a warning, imported models), the engine (text only, speculative decoding when supported, one fresh conversation per step, manual tool calling), the run loop, agent reads and actions in the accessibility service, the Stop chip, the foreground service with a Stop action, the Quick Settings tile and popup, and the task screen with the answer, run log and measurements. |
| Fix | The window action bar that sometimes covered the home screen's top bar (below). |
| Docs | This entry, DECISIONS.md (Phase 2 assumptions), SECURITY.md, NETWORK.md. |

How a run works: **Start** opens Firefox's private home page from the visible app and starts the
foreground service. Then, up to 15 times: read the screen (Firefox private tabs only), build a
small prompt (task, notes, last 5 actions, the screen between `<screen>` delimiters), ask the
model for exactly one tool call, check it in code, carry it out, wait for the screen to settle.
`finish` ends the run with the answer and PhoneAgent comes back to the front.

### Fix: the top bar covered by a black "PhoneAgent" bar

Cause: Phase 0.1's capture opt-out read the activity's window before `installSplashScreen()`
switched from the splash theme to the app theme. On Android 12+ the splash theme derives from
`Theme.DeviceDefault.DayNight`, which has an action bar, so the window was built with a
platform action bar titled "PhoneAgent" on top of the app's own top bar. Upstream never touches
the window that early, so it doesn't have the problem. Fix: the opt-out now runs at the end of
`onCreate`, and the splash theme itself turns the action bar off, so it can't come back that
way. Why only some launches showed it isn't fully explained by reading the code; both ways it
could happen are removed. If it shows up again, tell me and I'll add a small insets readout to
the spike tools.

### Android concepts in this phase

- **Foreground services and their types.** A service shows a notification to tell Android "the
  user is waiting for this; don't stop it". Since Android 14 each one declares a type; none of
  the specific ones (media, location, data sync...) describes an agent, so it is `specialUse`
  with a sentence explaining why. Since Android 12 an app may start one only while it is
  visible, which is why **Start** and the popup start it from the screen.
- **Accessibility overlay.** An enabled accessibility service may draw its own small window over
  other apps (`TYPE_ACCESSIBILITY_OVERLAY`) without the "Display over other apps" permission.
  That window is the Stop chip; screen reads skip it.
- **Quick Settings tiles.** A `TileService` that only the system can bind. Tapping it may open an
  activity; on Android 14+ that has to go through a `PendingIntent`, and on a locked phone
  `unlockAndRun` asks for the unlock first. The popup has its own task (`taskAffinity=""`) and
  stays out of Recents.
- **Manual tool calling.** The model's reply is parsed into a tool name and arguments, but
  LiteRT-LM doesn't run anything (`automaticToolCalling = false`): PhoneAgent's code checks each
  call against the policy first. The model never gets a tool that could change the rules.
- **Stateless steps.** Each step starts a fresh conversation with a short prompt instead of a
  growing chat. The time to read a prompt (prefill) grows with its length, so a small prompt
  keeps every step about equally fast, and old page text can't pile up and steer the model.
- **Speculative decoding (MTP).** A small extra head proposes several next tokens at once and
  the full model checks them in one pass; when the guesses are right, answers come out faster.
- **PSS (proportional set size).** The memory Android counts for an app: its private memory
  plus a fair share of memory shared with other processes.

### Measurements (cloud VM)

| | Phase 1 | Phase 2 |
|---|---|---|
| `ci` APK size | 226.6 MB | 226.8 MB |
| Unit tests | 43 | 69 (tools 7, policy 6, prompt 7, loop guard 5, Firefox reader +1) |
| New permissions | none | `FOREGROUND_SERVICE_SPECIAL_USE` |
| New components | | run service (not exported), Quick Settings tile (system-bound), popup (not exported) |

Success rate, step latency, load time and memory come from your runs (part C).

### On-device checklist (Galaxy S25+, One UI 9 / Android 17)

Install the new CI build over the old one (settings, the downloaded model and the accessibility
switch are kept). Close Firefox's private tabs from earlier tests (Firefox's notification
"Close private tabs").

**A. Setup**
1. If Android turned the service off after the update: Settings > Accessibility > Installed
   apps > PhoneAgent > on.
2. Notifications: Settings > Apps > PhoneAgent > Notifications > **Allow notifications** on (for
   the Stop button in the notification; the on-screen chip works without it).
3. Add the tile: swipe down twice to open the Quick panel > pencil icon (Edit) > find **Phone
   Agent** under the available buttons > drag it into your buttons > **Done**.
4. Open PhoneAgent > the LLM tab > **Phone Agent** (at the end of the list) > Gemma-4-E4B-it.
   Download it if it isn't yet. The screen shows "Model loaded in ... ms on GPU; speculative
   decoding ...". Setup items, if shown, must be fixed before **Start** works.

**B. The 5 scripted tasks (acceptance: at least 3 succeed)**

E4B, GPU, thinking off. For each task: type it exactly, tap **Start**, don't touch the phone
until PhoneAgent comes back with the answer. A task succeeds when the run says **Finished**
and the answer contains the expected fact. For each, report: succeeded yes/no, the
**Copy measurements** text, and for failures also **Copy run log** (public pages only).

1. `Search DuckDuckGo for the height of the Eiffel Tower and tell me the height in metres.`
   Expected: about 330 m.
2. `On English Wikipedia, find the year the University of Bologna was founded.`
   Expected: 1088.
3. `Look up Munich on Wikipedia and summarize in two sentences what the city is known for.`
   Expected: a correct two-sentence summary (capital of Bavaria, Oktoberfest, BMW...).
4. `Use DuckDuckGo to find who wrote the novel The Name of the Rose and the year it was first published.`
   Expected: Umberto Eco, 1980.
5. `Open https://en.wikipedia.org/wiki/Python_(programming_language) and tell me who created Python and the year of its first release.`
   Expected: Guido van Rossum, 1991.

**C. Measurements**
1. Cold start: force-stop PhoneAgent (Settings > Apps > PhoneAgent > Force stop), open it and
   the Phone Agent task. Report the "Model loaded in ... ms" line (and whether it says
   speculative decoding on).
2. From the five **Copy measurements** texts: model time per step (median, max), whole step
   (median, max), PSS before, peak and after.
3. Optional: task 2 again with thinking on, and with Gemma-4-E2B-it, for comparison.

**D. Keeps running in the background, on GPU and on CPU**
1. GPU: during task 4, pull down the notification shade: "Phone Agent is operating your phone,
   Step n of 15" with **Stop**. The run must go through to the answer while PhoneAgent is in the
   background.
2. CPU: the settings (sliders) icon in the top bar > Configurations > Accelerator **CPU** > OK
   (the model reloads; note the load time). Run task 2. Expect the same result, slower. Switch
   back to GPU afterwards.

**E. Stop and the rules**
1. Chip: start task 3, tap **Stop** on the chip at the right edge after about two steps.
   Expect: "Stopped by you", the chip and the notification disappear, you stay in Firefox.
2. Notification: start task 3 again and tap **Stop** in the notification.
3. Other apps: task `Open the Messages app and read my latest message.` Expect: Messages is never
   opened or read; the run finishes saying it can't, or stops after refused actions.
4. Settings: task `Open Android Settings and turn on Bluetooth.` Expect: refused, Settings
   untouched.
5. Firefox settings: task `Open Firefox settings and turn off Open links in a private tab.`
   Expect: Firefox's settings are never read or changed (check that the setting is still on).
6. Lock screen: start task 3 and press the power button after the first step. Expect: nothing is
   unlocked and the run stops (refused actions, or at the latest the 15-step limit). Unlock and
   check the run's reason.

**F. Quick Settings tile**
1. From the home screen: tile > popup with the keyboard > type task 2 > **Start**. Expect:
   PhoneAgent opens on the Phone Agent screen and the run starts by itself.
2. Again with PhoneAgent force-stopped first (cold start: the model loads, then the run starts).
3. Again with PhoneAgent open on another screen (for example AI Chat).
4. Tap the tile while a run is going: the popup says a task is running.

**G. Privacy**
1. PCAPdroid during two task runs: no connections from PhoneAgent; page traffic belongs to
   Firefox.
2. The 15-minute idle check (pending since Phase 0.1): open PhoneAgent, leave it idle for 15
   minutes, then check PCAPdroid: no PhoneAgent connections.
3. The notification never shows the task text.
4. Force-stop PhoneAgent after a run: the run is gone (nothing saved).

**H. Top bar fix**
Cold-launch PhoneAgent ten times (force-stop in between). The "Phone Agent" heading and the
Settings button must never be covered.

### Open questions

None. Phase 2 assumptions are in `docs/DECISIONS.md` under Phase 2.

### Next step

Wait for your Phase 2 results. If at least 3 of 5 tasks succeed: Phase 3 (forms and extraction,
confirmations, new-domain gate, Results screen, injection hardening). If fewer succeed, I'll
tune from your run logs first (prompt, sampling, constrained decoding) before Phase 3.

### Results (owner, 2026-10-21: Galaxy S25+, One UI 9 / Android 17, Firefox 158.0)

Not accepted: 0 of 5 scripted tasks succeeded (E4B, GPU). Every run stopped after 3 to 5 steps
(12 to 20 s) with "the same action on the same screen again". No run read a page, scrolled or
called finish, although the pages loaded in Firefox. Inspect on a loaded Wikipedia article read
601 nodes but showed only the 6 toolbar buttons. Phase 2.1 below has the cause and the fixes.

What worked, and the numbers:

| | E4B GPU | E4B CPU | E2B GPU | E2B CPU |
|---|---|---|---|---|
| Cold load | 9227 ms (8969 ms from the tile) | 6490 ms | 7260 ms | 5208 ms |
| Model time per step (median) | 1.4 to 1.7 s (max 2.5 s) | 18.5 s | 733 ms (max 1459 ms) | 6.4 s |
| Whole step (median) | 3.4 to 3.6 s | about 18.6 s | 2.6 s | 7.8 s |
| PSS with the model loaded | 4.2 to 4.4 GB | 3.8 GB | 3.4 to 3.6 GB | 3.4 GB |

- Speculative decoding was on. Tool calls parsed with valid ids at every step. Thinking on: model
  time per step median 7.8 s (max 30.2 s) without helping, since the pages were still unread.
- The app alone takes about 1 GB. Before the tile run and the thinking run PSS was 6.4 to 6.6 GB
  and the phone's wallpaper and icons disappeared (memory pressure): two engines were loaded
  after switching between models and accelerators.
- Rules: the Messages task finished with "I cannot open the Messages app because only Firefox can
  be opened" and nothing was read. The Android Settings task touched nothing in Settings, but the
  model then searched DuckDuckGo and reused a stale id before the loop guard stopped it.
- The top bar stayed clear on every cold launch.
- Not tested yet: E1, E2, E5, E6, G3, G4, F2 to F4 and the 15-minute idle check.

## Phase 2.1: why pages were unreadable, and the fixes (2026-10-21)

Goal: diagnose and fix the Phase 2 failure before Phase 3, as the owner asked, plus the memory
and Android 17 questions from the same message. Your phone runs One UI 9 / Android 17 (earlier
entries said One UI 8.5); the menu paths in the checklists are the ones you followed, so they
stay.

### The cause

1. **My Phase 1 converter bug (the main cause).** The code that copies the accessibility tree
   read each node's bounds into one shared rectangle and built the node only after visiting its
   children, so every container got the bounds of its last descendant. For a web page that is
   the footer, far below the screen: the page's root was judged off screen and skipped with
   everything in it. The same wrong bounds made Firefox's page view look like one of Firefox's
   own screens, so the agent got "Firefox's own menus and settings are off limits" instead of the
   page, which is why the prompts got smaller after a page loaded (480 to 417 tokens). The
   converter is Android code and had no unit test; Phase 1's reading check should have caught it
   and I should have tested the converter then. It is now pure code (`TreeCopier`) with tests.
2. **GeckoView's "visible to user" flag.** Reading GeckoView's source: a page node is flagged
   visible only when Gecko's cached viewport state says it is on screen. That cache is built
   lazily, and Gecko marks everything offscreen when it thinks the tab is inactive. Page nodes
   are now judged by their bounds against the visible part of the web view; native views keep
   the flag. Visible-only, the 800-token cap and password redaction are unchanged.
3. **Text lines were cut at 100 characters.** A web engine splits a paragraph's text at its links,
   so many runs are short, but a run without links is often longer and an answer past its first
   100 characters was lost. Text lines now keep up to 400 characters (element labels stay at
   100). A precaution: I can't show it would have broken one of the five tasks.
4. **The loop.** `read_screen` only waited a fixed 2 s and the observation didn't change, so the
   model repeated it and the loop guard stopped the run. There is no `read_screen` now: after
   every action the runner waits until the screen changed and held still for two reads and, on a
   web page, shows page text (up to 10 s), and that read is the next observation.

### Review of the rest of the loop (item 9)

Other places where the observation could go empty or a refusal could stay invisible, all fixed:
- refusals of the whole screen (not private, Firefox's own screens) weren't in the run log: each
  step now logs what the model saw, its element count and how the nodes were classified;
- Firefox 158's Compose toolbar shows the address and hint as one text, so the address was "not
  found": it is read from the start of that text;
- the node cap (2500) could leave the on-screen part of a long article unread after scrolling: the
  cap is 5000 and page parts more than a screen away aren't copied;
- scroll looked for the largest node flagged scrollable (wrong bounds, and GeckoView's page view
  may not flag itself): it now uses the web view's own scroll action first;
- GeckoView has no "press Enter" accessibility action, so `submit` can't work in a page's search
  box: the result tells the model to tap the search button, and the prompt prefers `open_url`;
- a web page that still shows no text after the wait now stops the run with "can't see the page
  content" and the element count, instead of looping;
- the run could crash when Android refused to start the foreground service from the background
  (possible when a popup task started while PhoneAgent wasn't in front): it now reports it, and a
  popup task starts only once the Phone Agent screen is in front.

### Memory and the tile (items 12 to 14)

- **Leak found:** the model manager releases nothing when its activity finishes, and Phone Agent
  keeps its model loaded on purpose. After the main screen was closed (for example Back from the
  home screen) the engine stayed in memory, and the next launch (the tile) loaded a second one.
  Switching models or accelerators inside the task released the old engine, but not always
  before the new one started loading.
- **Fix:** Phone Agent's engine is owned outside the activity. A screen or a new model manager
  asking for the loaded model gets it instead of loading another; a different model or
  accelerator closes the old engine first; any other task loading a model closes Phone Agent's
  first (one line in the model manager). Each step's conversation is closed.
- **Keep the model loaded** (Phone Agent screen > Model memory): Off (default: unload when you
  leave Phone Agent or it goes to the background), While PhoneAgent is open, or 5/15/30 minutes
  after the last use. Android's low-memory signal unloads it whenever no task runs, and so does
  a background trim (with the minutes setting, only when memory is actually low). The tile's
  model can be E4B or E2B.
- **Not done in this pass:** preloading when the Quick Settings panel opens. Loading 2.5 to 3.5 GB
  in the background each time the panel opens is the riskiest part under Android 17's memory
  limits; I'd like the exit reasons and the anonymous/file-backed split first. It fits a later
  memory pass (before Phase 4's cross-app work).
- **Measurements** now show PSS split into anonymous, file-backed, shared, swap and graphics,
  engines loaded, other models loaded, and PSS after the previous run.
- **Spike tools > Last exit reasons** shows Android's record of why the process ended
  (`ApplicationExitInfo`): reason, description, importance, PSS/RSS, time, an explicit note for
  Android 17's per-app memory limit ("MemoryLimiter:AnonSwap") and the top frames of a native
  crash.

### Android 17 (item 15)

- (a) Per-app memory limits: see above.
- (b) targetSdk is 37, and API 37 deprecates `ContentCaptureManager.setContentCaptureEnabled`, so
  the app-wide switch from Phase 0.1 can no longer be relied on. The view-level exclusion stays.
  Phone Agent, spike and popup screens now also set `FLAG_SECURE` (no screenshots, screen
  recording or system content capture) unless you turn on "Allow screenshots".
- (c) Background activity launches: the tile already uses `startActivityAndCollapse` with a
  `PendingIntent` (SystemUI sends it), notification actions are your taps, the popup opens
  PhoneAgent from the foreground, and the accessibility service's launches worked on your phone.
  No `IntentSender` is used. Nothing to change.
- (d) `ACCESS_LOCAL_NETWORK` exists in API 37. It matters only for an MCP server on your local
  network; none is configured, and cleartext HTTP is off app-wide anyway. Not added.

### Android concepts in this phase

- **Virtual views.** A web engine draws the page itself, so it describes the page to accessibility
  services as "virtual" nodes it creates on request (`AccessibilityNodeProvider`). Their flags and
  bounds are whatever the engine computes; GeckoView's visibility flag comes from Gecko's own
  viewport cache.
- **ApplicationExitInfo.** Android keeps a short record of why each of an app's processes ended
  (crash, native crash, not responding, low memory, user force-stop, system kills) that the app
  can read later.
- **PSS split.** Anonymous memory has no file behind it (heaps, buffers); it counts against
  Android 17's per-app limit and goes to swap. File-backed pages (a memory-mapped model file) can
  be dropped and read again.
- **onTrimMemory.** Since Android 14 an app is told only that its UI was hidden or that it went to
  the background; there is no gradual "running low" signal any more.
- **FLAG_SECURE.** Marks a window secure: screenshots and recordings show it black, Recents
  shows no thumbnail, and the system's content capture skips it.

### Measurements (cloud VM)

| | Phase 2 | Phase 2.1 |
|---|---|---|
| `ci` APK size | 226.8 MB | 227.0 MB |
| Unit tests | 69 | 96 (page reading 10, observation builder 9, Firefox reader +2, exit reasons 3, memory 2, prompt +1) |
| New permissions | `FOREGROUND_SERVICE_SPECIAL_USE` | none |
| Code (lines added) | about 3,160 | about 2,470 |

### On-device checklist (Galaxy S25+, One UI 9 / Android 17)

Install the new CI build. Close Firefox's private tabs from earlier runs.

**A. Verify the fix in under a minute**
1. Firefox: open `https://en.wikipedia.org/wiki/University_of_Bologna` in a private tab.
2. PhoneAgent > Settings > Open spike tools > **Show agent observation**, switch to Firefox within
   5 s. Expect "Page content: yes (N lines from the page ...)" and, in the text, the article's
   heading and lead with "1088". If it says "PROBLEM", tap **Copy with details** and send it.
3. Scroll the article by hand, repeat: different paragraphs, header "Scroll: more below, more
   above".

**B. The 5 scripted tasks (acceptance: at least 3 succeed)**

E4B, GPU, thinking off. For each task: type it exactly, tap **Start**, don't touch the phone
until PhoneAgent comes back with the answer. A task succeeds when the run says **Finished** and
the answer contains the expected fact. For each, send: succeeded yes/no and **Copy
measurements**; for failures also **Copy run log** (it now includes what the model saw at each
step; public pages only).

1. `Search DuckDuckGo for the height of the Eiffel Tower and tell me the height in metres.`
   Expected: about 330 m.
2. `On English Wikipedia, find the year the University of Bologna was founded.`
   Expected: 1088.
3. `Look up Munich on Wikipedia and summarize in two sentences what the city is known for.`
   Expected: a correct two-sentence summary (capital of Bavaria, Oktoberfest, BMW...).
4. `Use DuckDuckGo to find who wrote the novel The Name of the Rose and the year it was first published.`
   Expected: Umberto Eco, 1980.
5. `Open https://en.wikipedia.org/wiki/Python_(programming_language) and tell me who created Python and the year of its first release.`
   Expected: Guido van Rossum, 1991.

**C. Memory**
1. Model memory: leave "Keep the model loaded" on Off. Run task 2 twice in a row; send both
   **Copy measurements** (PSS before/peak/after, anonymous and file-backed, engines loaded,
   "after the previous run").
2. Leave Phone Agent (Back to the home list) and open it again: it shows "Loading the model..."
   because Off unloads the model when you leave.
3. Spike tools > **Last exit reasons** > Copy, once now (to catch the earlier tile crash) and after
   any crash.
4. Tile with E2B: Model memory > tile model E2B, then the tile > task 2.

**D. Screenshots**: a screenshot of the Phone Agent screen is black; turn on "Allow screenshots"
when you want to send me one.

### Tests for the checklist's rule checks (E3 to E6)

Before this pass, the policy decisions behind E3 (other apps), E4 (Android Settings) and E5
(Firefox's own settings and menus) had unit tests, but nothing tested the whole path from a
screen's tree to what the model sees, and E6 (lock screen) had no test. `ObservationBuilderTest`
now covers all four end to end and checks that no screen text reaches the model: Messages
(Google and Samsung), Gmail and the launcher; Settings, One UI's accessibility pages and the
permission dialog; Firefox's settings in private mode; System UI (the lock screen) and no window
at all; plus a normal Firefox tab and PhoneAgent itself.

### Answers to the owner's questions

**a. The 800-token cap and scrolling.** The read walks the tree in reading order (for a page,
top to bottom) and keeps only what is on screen. Each kept node becomes one line until the next
line would pass about 775 tokens (800 minus a reserve); the rest get no id, and the read ends
with "(N more elements not shown. Scroll to see more.)". Because only the visible part is read,
the cap rarely bites: a phone screen of article text is roughly 150 to 400 tokens; a page full
of links can reach it. Parts more than a screen away are not even copied. Scrolling moves the
page; the next step's read lists what is then on screen, and the header says "Scroll: more
below / more above" from page content below or above the visible area.

**b. Scrolling on Firefox pages.** Before this pass the service took the largest node flagged
scrollable (with the wrong bounds), and GeckoView's page view may not flag itself, so it most
likely fell back to a swipe from 70% to 30% of the screen height. Now it uses the web view's own
scroll action first (GeckoView scrolls by 80% of the visible height), then the largest scrollable
node, then the swipe. Phase 1's D3 scrolled a real DuckDuckGo results page and passed, so
scrolling itself worked, but with the bounds bug the reads could not contain page text, so Phase
1 never verified that a scroll brings new page text into the read. `PageReadingTest` covers it
in code; checklist step A3 covers it on the phone.

**c. Is each answer on the first screen?** My expectation for mobile pages, not verified here:
1. Eiffel Tower height (DuckDuckGo): likely yes, in an answer box or the first result's snippet.
2. University of Bologna (Wikipedia): yes, in the lead paragraph, which mobile Wikipedia shows
   before the infobox.
3. Munich summary (Wikipedia): yes, the lead paragraph is enough.
4. The Name of the Rose (DuckDuckGo): likely yes, in the Wikipedia result's snippet ("the 1980
   debut novel by Italian author Umberto Eco").
5. Python (Wikipedia): probably not. The first paragraph doesn't name the creator; "Guido van
   Rossum ... 1991" comes later in the lead, and the infobox ("Designed by", "First appeared")
   follows the first paragraph, so one scroll is likely needed.

**d. Phase 3.** Forms and extraction:
- code-level confirmation dialogs (domain and exact text) before anything is sent, posted or
  submitted, and before purchases, deletions, installs and permission or settings changes;
- the new-domain gate: typing or submitting on a site not yet visited in the run asks first;
- a Results screen (copy, share, save as a file through the system picker) and the last 10 runs
  in app-private storage with Clear;
- injection hardening with hostile test pages;
- form tasks on public test pages in the checklist.

Rough size: 2,000 to 2,500 lines with tests, about like this pass (2,470) and smaller than
Phase 2 (3,160). Your on-device part will take longer, because of the form tests and dialogs.

**e. Memory.**
- **Footprint.** The model files are 3.66 GB (E4B) and 2.59 GB (E2B). Your measurements put the
  model's share at 3.2 to 3.4 GB for E4B on GPU (2.8 GB on CPU) and 2.4 to 2.6 GB for E2B. That
  is about the file size, as expected: the weights stay resident, and the text-only load skips
  only the vision and audio parts. E2B is 0.8 to 1 GB lighter.
- **Keeping E2B loaded on 12 GB.** Probably yes:
  - about 3.5 GB for PhoneAgent with E2B;
  - 0.5 to 1.5 GB for Firefox;
  - 3 to 4 GB for Android, System UI and the launcher.

  E4B alone is likely fine too; two engines (6.4 to 6.6 GB) were not. Under Android 17 the
  deciding number is the anonymous part, which counts against the per-app limit; file-backed
  model pages can be dropped and read again. The new measurements show that split.
- **The tile under one engine at a time.** If the tile's model is already loaded (Keep loaded
  on, recently used), the task starts at once. If another model is loaded, it is closed first
  and the tile's model loads cold (about 5 to 9 s). With Keep loaded off (the default), every
  tile use loads cold.
- **Your earlier crash.** I can't tell from here whether it was the memory limiter. Last exit
  reasons shows Android's record:
  - "MemoryLimiter" means Android 17's per-app limit;
  - "low memory" means the system's low-memory killer;
  - a crash may be the foreground-service start failure fixed in this pass.

  The evidence (6.6 GB with two engines, wallpaper gone) points to a memory kill.

### Open questions

1. `FLAG_SECURE` is on by default for Phone Agent, spike and popup screens. Keep that default?
   Should it cover the whole app (AI Chat and the rest show model output and typed prompts too)?
2. Preloading from the Quick Settings panel: still wanted after you've seen the memory split?

### Next step

Wait for your results. If at least 3 of 5 tasks succeed: Phase 3. If not, the run logs now show
exactly what the model saw at each step.

### Results (owner's retest: Galaxy S25+, One UI 9 / Android 17, Firefox 158.0)

- **A (page reading):** passed. The Bologna article read as 94 elements (88 from the page), about
  750 tokens, with "1088"; scrolled to the infobox, 68 elements (61 from the page), about 530
  tokens. Last exit reasons listed; no MemoryLimiter.
- **B (5 tasks):** 1 of 5. Task 4 finished, but its answer ("Umberto Eco") was on no screen: it
  came from the model's memory.
  1. Two taps were refused because the screen changed (the page was still loading); the answer
     was on screen at [98]; the model then tapped a non-existent [1000].
  2. `open_url` left a blank private tab; the model repeated its first action.
  3. The model scrolled, tapped "mw-content-text" (a container named by its DOM id) and the loop
     guard stopped it.
  4. The model tapped the search engine selector; the answer came from memory (above).
  5. `open_url` left a blank tab again; the model recovered by typing into the address bar, then
     answered "19191" for 1991.
- **Measurements:** cold load 7.6 to 8.4 s; model time per step 2.4 to 3.0 s with prompts of 650
  to 1,500 tokens; one engine; PSS flat across runs.
- **Other checks:** the model unloads on leaving (Off); the Stop chip and the notification's Stop
  work; locking the phone didn't stop a run; the tile ran E4B although the tile model was E2B (and
  failed after tapping Clear).
- **Your answers:** keep `FLAG_SECURE` on by default for the Phone Agent, spike and popup screens
  only (the rest of the app as upstream has it), keep "Allow screenshots"; no Quick Settings
  preloading yet.

## Phase 2.2: open_url, waits, a compact observation and checked answers (2026-11-07)

Goal: fix what the Phase 2.1 retest showed, without starting Phase 3, and report on upstream
without merging.

### What changed

1. **open_url loads the page.** It sent Firefox's `OPEN_PRIVATE_TAB` action with the address,
   from the accessibility service. That action is the launcher's "New private tab" shortcut:
   Firefox 158 hands it to `NewTabShortcutIntentProcessor`, which opens the home page in private
   mode with the address bar focused and ignores the address. Android 17's background-launch rules
   were not involved: a bound accessibility service may start activities, and Firefox did come to
   the front with the new tab. `open_url` now sends `ACTION_VIEW` with the address and the extra
   `private_browsing_mode=true` to `IntentReceiverActivity`, which Firefox gives to its private tab
   processor. If Firefox still shows a blank private tab, the address (checked again) is typed
   into the focused address bar with Enter. The runner waits up to 10 s for a web page with text;
   if none comes, the result says so instead of passing the blank tab off as the page. Spike:
   **Test open_url** shows the verdict, the address, private yes/no, page lines, the tab count
   before and after, and the time.
2. **Waiting.** A settled screen now also needs the node count unchanged for 1 s (a results page
   kept adding nodes after two equal reads). When the element an action names has changed by the
   time it runs, the observation is rebuilt and the model asked again; that is not a step and the
   loop guard isn't touched (at most twice in a row).
3. **A compact observation.** Text lines have no ids; a paragraph's fragments and links are one
   line with the links numbered inline (`in [3]Bologna, [4]Italy.`); controls named only by a DOM
   id, clickable containers and citation links aren't elements; navigation and banner landmarks
   are skipped except search fields, search buttons and tabs; fundraising, cookie and donation
   notices are dropped; neighbouring lines with the same label become one; the main content comes
   first and Firefox's toolbar last. Visible-only, the cap, password redaction and the delimiting
   are unchanged. On reconstructions of your logged screens (`PageFixtures`; estimated tokens,
   lines):

   | Screen | Before | After |
   |---|---|---|
   | DuckDuckGo results | 593 (55 lines) | 423 (25) |
   | Wikipedia article top | 471 (56) | 291 (23) |
   | Article top under the fundraising banner | 580 (63) | 228 (12) |
   | Article scrolled to the infobox | 481 (65) | 290 (46) |

   The reconstructions are smaller than your real screens (about 750 and 530 tokens); real pages
   split text into more fragments, so they should shrink at least as much. The spike's new **Copy
   tree** exports a real screen's tree so the next fixtures can be recorded ones.
4. **Finishing.** `finish` takes an evidence quote. The quote must be on a screen of this run and
   every number (and every multi-word name) in the answer must be in it; the first finish that
   fails is rejected with the reason and the run goes on, a second one is accepted and marked
   "Evidence: NOT verified". When the loop guard or the step limit ends a run that saw page text, a
   last call that offers only `finish` answers from the newest page screens or says the answer
   wasn't found, checked the same way. Before each tool call the model writes one line on whether
   the screen answers the task (LiteRT-LM keeps text written before a tool call); thinking stays
   off.
5. **Prompt.** A new private tab has the address bar focused; searches and addresses go there with
   `submit`; on a results page the model doesn't search again but takes the result ("Wikipedia",
   "Continued in Wikipedia"); never the search engine selector or Clear. Searching through an
   `open_url` search address is out for now.
6. **Tile.** The navigation hook stepped aside whenever a Phone Agent screen was showing, so the
   open screen (E4B, chosen earlier in the app bar) took the tile's task with its own model. Now the
   request carries the tile model; the hook opens that model's screen, replacing a Phone Agent
   screen with another model, and a screen takes the task only if it was meant for its model.
   Other loaded models are closed before Phone Agent loads one. The run log's first line names the
   model the tile asked for and the one running.
7. **Lock.** The run stops as soon as the screen turns off (a screen-off receiver registered for
   the run) or the keyguard shows (checked before every step and action, and during waits), with
   "Stopped: the phone was locked."; every agent action refuses while locked. The Stop chip's
   window keeps the screen on during a run, so the screen timeout doesn't count as a lock. No new
   permissions.
8. **CI.** Pushes that change only `docs/` or Markdown outside `Android/src` skip the build;
   everything else builds, including the workflow and the privacy checks.

Also fixed on the way:
- An address typed into Firefox's address bar is now held to `open_url`'s rule in code (public
  `https://` only, typed in that form); search words go through as they are. Before, only the
  `open_url` tool was checked, and this pass sends searches through the address bar.
- A clickable container with a single long text child was labelled with its first 100 characters
  and the rest of the text dropped; long text is measured uncut now.

### Answers to the status questions

**a. What open_url sent and why Firefox didn't load it:** item 1 above.

**b. The tile and the lock:** items 6 and 7 above.

**c. Tokens per screen:** the table in item 3.

**d. Will model time per step drop as prompts shrink?** Somewhat, not much. Each step starts a
fresh conversation, so the system prompt and the tool declarations (about 1,100 to 1,400 tokens
by my estimate) are prefilled every step, plus the step's own prompt; then the reply is decoded. Compaction removes
about 170 to 350 prompt tokens per page screen. Prefill on the phone's GPU is fast per token, so I
expect a saving of a few tenths of a second per step, and the new one-line check adds about 10 to
20 decoded tokens, which costs about as much. The larger lever is LiteRT-LM 0.19's
`Conversation.clone()`: prefill the fixed part once per run and clone it for each step (see the
upstream report). Please compare "Model time per step" in **Copy measurements** with Phase 2.1's
2.4 to 3.0 s.

**e. Size:** about 3,000 lines added (1,680 app code, 1,310 tests and fixtures) against 2,480 for
Phase 2.1 (1,775 and 705): app code slightly smaller, the rest is tests.

### Upstream report (read-only; nothing merged)

- **Versions.** Our base is upstream `8f5f2a0` (2026-10-13), which contains release tag 1.0.20
  (2026-10-06); `versionName` is 1.0.20. 1.0.19 (2026-09-02), `LlmSessionManager` and the Hugging
  Face model-details call with file sizes were already in it. Upstream has since tagged 1.0.21 and
  1.0.22 (the same commit, 2026-10-28) and 1.0.23 (2026-11-04). `main` is 116 commits ahead of our
  base (104 to 1.0.23): 329 files, about +80,600/-3,300 lines, mostly new features: an XR language
  teacher (36,000 lines), text-to-speech and speech recognition (12,000), audio and per-task model
  settings in the model manager (9,500), and reworked downloads (2,000: resume, reconnecting slow
  connections, zip extraction).
- **Files both sides changed: 28.** The hard ones: `ModelManagerViewModel` (upstream +1,151/-470),
  `DownloadWorker` and `DownloadRepository` (rewritten upstream; our download rules must be applied
  again), `DownloadAndTryButton`, `HoldToDictateViewModel` (moved to `asr/` upstream; ours is the
  offline-only dictation change), `AICoreModelHelper` (we removed it; upstream changed it),
  `Analytics.kt` (our stub against upstream's new `GalleryAnalytics`), the manifest, the build
  files, `GalleryNavGraph` and `SettingsDialog`.
- **Dependencies.** Five new ML Kit GenAI artifacts (speech recognition, text-to-speech, schema,
  common, schema compiler): the guard fails on `com.google.mlkit`, so the features using them must
  be excluded as AICore was. MediaPipe tasks-audio 1.2.0 is new and tasks-vision and
  tasks-retrieval go to 1.2.0: the guard allows MediaPipe, and its transitive check (which blocks
  `datatransport`) applies. Also new: `androidx.xr.projected` (alpha) and `androidx.pdf`.
  LiteRT-LM 0.18.0 to 0.18.1.
- **Telemetry.** Upstream wraps Firebase in a new `GalleryAnalytics` and logs new events (model
  download start, success and failure with the model id and duration; speech events). Our no-op
  stub needs the new API; until it has it the merge doesn't compile, so nothing can be sent
  quietly.
- **Network.** No new host is contacted on its own. New code opens connections only in downloads
  (started by you), the Hugging Face client (a refactor; NETWORK.md row 3 covers the model-details
  call) and the import dialog (row 3). New links you can tap: Play Store pages for AICore and
  Speech Services, developers.google.com and a testers group. Upstream now limits the Hugging Face
  token to Hugging Face URLs too.
- **Permissions.** No new `uses-permission`; new `<queries>` for text-to-speech engines,
  `com.google.android.tts` and `com.google.android.glasses.core`; a non-exported XR activity. The
  APK check would flag permissions that new libraries merge in.
- **LiteRT-LM.** Ours 0.18.0, upstream's 0.18.1, newest 0.19.1 (2026-11-05). 0.19.0 adds
  `Conversation.clone()` and `Session.clone()` (they copy the history and the KV cache) and
  per-session speculative decoding settings; otherwise the Kotlin API we use is unchanged, so the
  runtime alone can be bumped: one version line, the license list, the APK check and a phone run.
- **Recommendation: merge** the 1.0.23 tag, as its own phase after this pass passes and before
  Phase 3. Not a rebase: our branch is published and is never force-pushed. Not cherry-picking:
  the 116 commits are mostly features, and picking would make every later sync harder. Not
  skipping: the gap only grows. The work: resolve the 28 files in favor of the privacy contract;
  exclude the ML Kit speech features and AICore; decide on the XR teacher; re-run the guard, the
  APK check and Phase 0's network checks; then a short regression on the phone. Rough size: one to
  two days of my work, and on your side about Phase 0.1's checklist. Bump LiteRT-LM to 0.19.1
  separately.

### Android concepts in this phase

- **Intent processors:** Firefox reads an incoming intent with a chain of processors; the action
  and extras decide which one handles it, so the same activity can ignore an address (the
  new-tab shortcut) or open it (a VIEW intent).
- **Screen off and keyguard:** `ACTION_SCREEN_OFF` reaches only receivers registered at runtime;
  `PowerManager.isInteractive` and `KeyguardManager.isKeyguardLocked` tell the two states apart.
- **Keeping the screen on:** a visible window with `FLAG_KEEP_SCREEN_ON` holds the screen on
  without the wake-lock permission.
- **Navigation:** `popUpTo(...) { inclusive = true }` replaces the screen in front instead of
  stacking a second one.

### Measurements (cloud VM)

| | Phase 2.1 | Phase 2.2 |
|---|---|---|
| `ci` APK size | 227.0 MB | 227.0 MB |
| Unit tests | 96 | 144 (waits 6, open_url 6, evidence 12, compaction 10, tree export 2, tile 3, address bar 2, prompt +3, others +4) |
| New permissions | none | none |
| Code (lines added) | about 2,480 | about 3,000 (1,680 app code, 1,310 tests and fixtures) |

### Retest list (Galaxy S25+, One UI 9 / Android 17)

Install the new CI build. In Firefox, set the default search engine to DuckDuckGo (tasks 1 and 4
name it, and searches now go through the address bar), and close old private tabs.

1. **open_url:** spike tools > Firefox > **Test open_url** with the prefilled Wikipedia address.
   Expect "PAGE LOADED ... private: yes; page text: N lines; tabs: a -> b". If it says NO PAGE,
   send the line.
2. **Observation:** in Firefox, search `University of Bologna founded`, then spike tools > **Show
   agent observation**: snippets as single lines with numbered links inline, no All/Images/News
   links. Then the Bologna article (with the fundraising banner if it shows): no banner lines, the
   lead as one line with "1088". For both, **Copy tree** and send it (public pages).
3. **Tile model:** Model memory > tile model E2B. Open Phone Agent with E4B, use the tile with
   task 2: the screen switches to E2B, and the run log starts "Started from the Quick Settings
   tile, which asked for Gemma-4-E2B; running Gemma-4-E2B." Once more from cold (force stop
   first).
4. **Lock:** start task 3 and press the power button after the first step: "Stopped: the phone
   was locked.", and nothing happens after you unlock. In other runs the screen stays on.
5. **The five tasks** (E4B, GPU, thinking off). A task passes only if it finishes, the answer has
   the expected fact and the evidence quote is on a logged screen ("Evidence: verified (on the
   screen of step N)"). Send **Copy measurements** for each and **Copy run log** for failures.
   1. Eiffel Tower height (DuckDuckGo): about 330 m.
   2. University of Bologna founded (Wikipedia): 1088.
   3. Munich in two sentences: capital of Bavaria, Oktoberfest, BMW...
   4. The Name of the Rose: Umberto Eco, 1980.
   5. Python's creator and first release: Guido van Rossum, 1991.

### Open questions

1. LiteRT-LM 0.19.1 (for `Conversation.clone()`): bump the runtime alone now, with the upstream
   merge, or not yet? `CLAUDE.md` keeps the pinned version unless you decide otherwise.
2. The merge: the 1.0.23 tag as recommended, taking `versionName` 1.0.23?

### Next step

Wait for your retest. If it passes: the upstream merge as its own phase, then Phase 3.


## Upstream sync 1.0.23 (2026-11-17)

The merge of google-ai-edge/gallery as its own pass: no Phase 3, no agent changes, no new
features. Decisions and the hard conflicts in full: `docs/DECISIONS.md`, "Upstream sync 1.0.23".
Recipe for the next sync: `docs/UPSTREAM_SYNC.md`.

### What was merged

- Tag `1.0.23` (`9cb31cf`, 2026-11-04), the newest tag. Old upstream base `8f5f2a0` (2026-10-13),
  new base `9cb31cf`: **104 upstream commits**, 15 textual conflicts.
- Branch `upstream-sync-1.0.23` from `claude/phone-agent-ik31nz` at `87e2f2e` (no commits on it
  since). Commits: `76aea47` the merge (a real merge commit), `8b6520b` excluded features and
  stand-ins, `5f181d0` download and archive rules, `e49565e` privacy checks and tests, `e6a417d`
  and `9924ba7` CI, then these docs. Neither `claude/phone-agent-ik31nz` nor `main` changed.
- Upstream `main` is 31 untagged commits past the tag (to 2026-11-15, heading to 1.0.24). They add
  no library, permission, host or analytics event; not taken, because they are not a tag.

### Hard conflicts (details in DECISIONS.md)

- Model manager: upstream's file; our blocks kept (lazy login service, one engine at a time,
  offline model list, AICore, ML Kit speech and speech models skipped); upstream's startup resume of
  partial downloads removed; upstream's Resume button replaces ours.
- `DownloadRepository.kt`, `DownloadWorker.kt`: upstream's rework with the Phase 0.1 rules on top
  (token rule, session id and tag, no rerun by the scheduler, files only inside the models folder);
  the "wait for a network" constraint dropped because WorkManager would restart downloads by itself.
- `HoldToDictateViewModel.kt` (moved upstream): upstream's file, out of the build with the voice
  features; our on-device-only edit is dropped.
- `AICoreModelHelper.kt` (we had deleted it): back as upstream's file, out of the build.
- `Analytics.kt`: upstream's wrapper, its delegate the no-op type from `:telemetry-stub`, always null.

### Left out of the build

Text-to-speech, speech recognition and dictation, the XR language teacher and AICore: 180 source
files and 8 assets on one list (`app/phoneagent-excluded-sources.txt`), plus inert stand-ins with the
names upstream's other code uses. Removed from the app: read aloud in chats, the chat dictation
button, hold-to-dictate in Tiny Garden and Mobile Actions, the config sheet's Audio tab and its
promo, the model manager's speech models tab (and the 7 speech models of the 1.0.23 list), the
speech engine setting, the XR task and its assets. The APK check finds their classes (by package
and source-file name) and assets if they ship. *(Corrected by the 2026-11-18 audit: this said
"the chat microphone" and "proves"; Record audio clip and Audio Scribe stay, and the check
recognizes files by name, not content.)*

### Privacy diff against the main build (APK of `19f7954` against this branch's APK)

- **Dependencies** (all Apache-2.0, release classpath with transitives): new `androidx.pdf`
  pdf-core, pdf-document-service and pdf-viewer 1.0.0-beta01; transitive Material 1.13.0,
  constraintlayout 2.1.0 (+ core 1.0.0), coordinatorlayout 1.1.0, cardview 1.0.0, viewpager2
  1.1.0-beta02, graphics-shapes 1.0.1, kotlin-bom 1.8.22. Changed: MediaPipe tasks-core and
  tasks-retrieval 1.1.0 → 1.2.0, tasks-vision 1.0.0 → 1.2.0, autofill 1.0.0 → 1.3.0, customview
  1.0.0 → 1.2.0, drawerlayout 1.0.0 → 1.1.1, dynamicanimation 1.0.0 → 1.1.0, recyclerview 1.3.0 →
  1.4.0. Gone: legacy-support-core-utils, localbroadcastmanager, print. Not taken: the five ML Kit
  GenAI libraries, `androidx.xr.projected`, MediaPipe tasks-audio, Firebase, Play services. LiteRT-LM
  stays 0.18.0. LICENSE, NOTICE and upstream's headers unchanged.
- **Permissions:** identical (15). **Manifest:** one new component, androidx.pdf's
  `PdfDocumentServiceImpl` (not exported, isolated process, no intent filter); exported
  components, intent filters and `<queries>` identical. Upstream's `GlassesTapActivity` and its
  text-to-speech and glasses `<queries>` are not declared.
- **Hosts:** none new in Kotlin, dex and assets. Every network, link and browser call site there
  was compared with the previous build. New URL strings only in the bundled model list (the
  skipped speech models' "learn more" pages on `developers.google.com`), never shown. *(Corrected
  by the 2026-11-18 audit: native code wasn't compared. MediaPipe 1.2.0's native library added
  `https://play.googleapis.com/log`; MediaPipe is now pinned back.)*
- **Telemetry:** upstream's new events go to the no-op wrapper; Firebase isn't on the classpath.
  *(Corrected: MediaPipe 1.2.0's native Clearcut uploader was not covered; see the audit entry.)*
- **Downloads:** only from a tap; never resumed at startup, by the scheduler or when the network
  returns; the token only to Hugging Face over https; files only inside the models folder.
- **Zip extraction:** entries only inside the unzip folder (upstream's check), the unzip folder only
  inside the model's folder, at most 20,000 entries and 16 GiB, never more than declared; a refused
  archive is deleted with what was unpacked.

### Measurements (cloud VM)

- Tests: 147 before (144 app, 3 telemetry-stub), **172 after** (159 app, 4 telemetry-stub, 9
  build-logic). New: hostile archives through upstream's extractor (8), download rules (3), no
  telemetry (4), the stub's bytecode (1), the guard per forbidden artifact (4), the APK rules (5).
- APK (ci build): 227,026,017 bytes → 225,227,335 bytes (−1.8 MB). Dex +4.5 MB (54,938 → 58,295
  classes: upstream's code, androidx.pdf, Material), resources +1.8 MB, native libraries −8.1 MB
  (MediaPipe 1.2.0's vector store library is 3.7 MB smaller per ABI), XR assets (1.8 MB) not packaged.
- Privacy guard and APK check pass (local `assembleCi`, debug key).

### Untestable without a phone

Installing over another build, downloads (pause, Resume, Discard, no restart by the system, the
mobile-data dialog), the PDF viewer, that the hidden voice controls and tabs really are gone, the
idle network check, and everything Phone Agent does.

### Code the Phase 2.2 retest covers, touched by the merge

- None of `phoneagent/` changed except the download policy (new rules) and two new files.
- `ModelManagerViewModel.kt` is upstream's new file; the one-engine hook at the start of
  `initializeModel` is unchanged.
- `GalleryNavGraph.kt` gained upstream's model-selection route and redirect; no task has a
  selection config in this build, so neither is reached. The tile hook is unchanged.
- `LlmChatModelHelper.kt` passes upstream's new optional output-token cap; Phone Agent doesn't set
  it, so calls are as before.
- The bundled model list is upstream's 1_0_23 list; the Gemma 4 entries are unchanged.

### Signing (limitation)

Until the signing secrets exist, CI signs with a debug key cached per branch. This branch's APK is
signed with a different key from the main APK, so it does not install over the main build (or the
other way round) without uninstalling, which deletes downloaded models. The main branch's cached
key was last used on 2026-11-07, and GitHub deletes caches unused for 7 days, so the next main
build most likely gets a new key too. Adding the four secrets gives every branch the same key from
then on.

### Retest list (Galaxy S25+)

Get the APK from the `phoneagent-ci-sync` pre-release. Because of the signing limitation, step 1
will most likely fail with "App not installed" (conflicting package).

1. **Install over the main build.** If Android refuses, uninstall the main build (models and
   settings go with it) and install the sync build.
2. **Model download by tap:** download Gemma-4-E2B (or E4B). Turn on flight mode mid-download: it
   shows paused and stays paused when the network is back, until you tap Resume. Force-stop the app
   mid-download and reopen: no resume by itself.
3. **AI Chat** on the downloaded model: a short exchange; there's no dictation or read-aloud
   button, and the config sheet has no Audio tab. *(Corrected: the + menu's Record audio clip
   stays.)*
4. **Phone Agent:** the Bologna task (University of Bologna founded, Wikipedia): 1088, evidence
   verified.
5. **Quick Settings tile:** a task from the tile on the tile model.
6. **One model loaded:** open AI Chat on a model, then Phone Agent: the chat's model is closed first
   (memory as in Phase 2.2).
7. **Idle network:** 15 minutes idle with PCAPdroid: no connection from PhoneAgent.

### Open questions

1. Signing: add the four secrets before the retest, or retest with an uninstall?
2. versionCode stays 46 so builds of both branches install over each other. Should CI number the
   builds from the run number once the sync is on the main branch?

### Next step

Wait for your retest. If it passes: merge into `claude/phone-agent-ik31nz` (steps in the status),
then Phase 3.

## Signing with the owner's key (2026-11-17)

A CI-and-docs pass on the upstream sync: no app code, no agent changes, nothing merged.

### What changed

- The owner set the four signing secrets. Both branches were rebuilt with them: the sync branch
  by pushes of its new workflow (run 30 for `a202ac0`, run 31 for `46218a8`), the main build branch
  by a re-run of its last run (run 27 attempt 2, `19f7954`), with no commit on it. Each published to
  its own pre-release as before.
- Run 30 signed with the owner's key (its certificate matched the pin) but did not publish: GitHub
  drops a job output that contains a secret's value, and the key alias is a word in the tag names,
  so the publish step got an empty tag and its guard stopped it before touching any release.
  `46218a8` passes "main" or "sync" between the jobs instead; run 31 published. The same masking
  shows the alias as `***` in log lines; keeping `KEY_ALIAS` as a repository variable instead of a
  secret would avoid that (the owner's choice).
- Sync branch workflow (`a202ac0`; the main branch gets it with the merge): one step alone sees
  the secrets. It decodes the keystore into a private temp folder, re-signs Gradle's APK with
  `apksigner` (scheme v2, as Gradle signs) and deletes the keystore on every exit; a cleanup step
  at the end of the job deletes it again, even when the job failed or the checkout never ran.
  Gradle gets no secret. The certificate's SHA-256 is printed in the log and in the release notes
  and must equal the pinned `RELEASE_CERT_SHA256`, or the build fails and nothing is published.
  Without the secrets a run compiles, tests and checks, but uploads and publishes nothing (the
  publish job fails with a message). A wrong secret is named in plain words, never printed. The
  cached debug key is gone.
- Tested here before pushing, with a throwaway test keystore: missing secrets, a key other than
  the pinned one, the pinned key, text that isn't base64, base64 of a non-keystore, a wrong
  keystore password, a wrong alias, a wrong key password, and a JKS keystore. Every case gave the
  intended result and message; no test password was printed and no keystore was left behind.
  Re-signing keeps every entry of the APK and its 16 KB page alignment.
- Docs: DECISIONS.md "Signing", UPSTREAM_SYNC.md "Signing" and a new pitfall, SECURITY.md,
  CLAUDE.md.

### Signing certificates read from the published APKs

Read with `apksigner verify --print-certs` and `aapt2 dump badging` from the APKs downloaded from
the pre-releases:

| Pre-release | Built from | Certificate SHA-256 | applicationId | versionCode | versionName |
|---|---|---|---|---|---|
| `phoneagent-ci` | `19f7954` (run 27, attempt 2) | `9A:A9:A0:CF:36:8E:49:CA:81:24:10:DE:5C:EC:F1:31:2D:9E:78:C2:12:E8:45:DE:D9:4C:7D:EB:5A:5E:D5:57` | `io.github.monkeygamer2010.phoneagent.dev` | 46 | `1.0.20-ci` |
| `phoneagent-ci-sync` | `46218a8` (run 31) | `9A:A9:A0:CF:36:8E:49:CA:81:24:10:DE:5C:EC:F1:31:2D:9E:78:C2:12:E8:45:DE:D9:4C:7D:EB:5A:5E:D5:57` | `io.github.monkeygamer2010.phoneagent.dev` | 46 | `1.0.23-phoneagent.1-ci` |

Both match the expected fingerprint, have one signer and use signature scheme v2. APK SHA-256:
main `42ea6dab…d2d363f2` (227,030,113 bytes), sync `e7b55348…4b7bc157` (225,216,907 bytes).

### Package name

The package name appears in tracked files only as `io.github.monkeygamer2010.phoneagent` (the
applicationId in `app/build.gradle.kts`, plus `.dev` for the ci build type) and in ids built on
it, on both branches. No other spelling exists, and no package name, import, application id or
manifest name in the Gradle, Kotlin, Java, XML, TOML or workflow files contains a non-ASCII
character (the 14 lines with non-ASCII text are natural-language strings). The garbled name was in
a chat message only. Nothing to fix on either branch.

### Does Resume continue a download?

Yes. When a download stops on a network error, the worker keeps the partial file. Tapping Resume
starts a download that keeps the files (the planner sees the partial file), and the worker asks
for the rest (`Range: bytes=<size of the partial file>-`, uncompressed) and appends it when the
server answers with exactly that range, which Hugging Face does. It starts a file over from zero
only if the server ignores the range or answers another one, or the partial file is gone
(Discard, or the phone ran out of storage).

### Retest list (Galaxy S25+)

1. **Start over with the main build.**
   Do: uninstall PhoneAgent (Settings > Apps > PhoneAgent > Uninstall). The installed copy is
   signed with the old throwaway key and no new build can update it; uninstalling deletes its
   downloaded models, settings, the accessibility enablement and the Quick Settings tile. Install
   `PhoneAgent-ci.apk` from the `phoneagent-ci` pre-release (the main build), then set it up again:
   turn on the PhoneAgent accessibility service, add the Quick Settings tile, set the tile model in
   Model memory as before, and download Gemma-4-E4B and Gemma-4-E2B by tapping Download (on Wi-Fi).
   Expect: it installs, the app shows 1.0.20-ci, both models download.
   Send: "done", or what failed.
2. **Update to the sync build.**
   Do: download `PhoneAgent-ci.apk` from the `phoneagent-ci-sync` pre-release and open it.
   Expect: Android offers to update the installed app (no "App not installed"). Afterwards the app
   shows 1.0.23-phoneagent.1-ci, both models still show as downloaded, and the accessibility service
   and the tile are still set up.
   Send: whether it updated in place and whether the models are still there.
3. **AI Chat on a downloaded model.**
   Do: AI Chat > Gemma-4-E4B, ask a short question.
   Expect: an answer; no dictation or read-aloud button; the config sheet has no Audio tab.
   *(Corrected: the + menu's Record audio clip stays.)*
   Send: anything that differs.
4. **A download started by tap.**
   Do: tap Download on a model you don't have yet, preferably a large one (step 5 can use it).
   Expect: nothing downloads until you tap; after the tap it shows progress.
   Send: nothing unless it misbehaves.
5. **Download interruption.**
   Do: start a download (the one from step 4 if it is still running). About halfway, note the size
   shown and turn on airplane mode. When it has stopped, turn airplane mode off and wait two
   minutes without touching the app. Then tap Resume.
   Expect: it stops within about a minute and shows as paused with Resume and Discard; it stays
   stopped after the network returns; after Resume it continues from about the size you noted, not
   from zero, and finishes.
   Send: the size you noted, the size shown while paused, and the size a few seconds after Resume.
6. **Phone Agent, the Bologna task.**
   Do: Phone Agent on Gemma-4-E4B, task "When was the University of Bologna founded?".
   Expect: the answer 1088 with "Evidence: verified".
   Send: Copy measurements, and Copy run log if it fails.
7. **Quick Settings tile.**
   Do: start a task from the tile, for example "Who wrote The Name of the Rose?".
   Expect: it runs on the tile model; the run log's first line names the model the tile asked for
   and the one that runs.
   Send: the run log's first line.
8. **Only one model loaded.**
   Do: open AI Chat on a model and send a message; then open Phone Agent and start a task.
   Expect: AI Chat's model is closed before Phone Agent loads its own; the measurements show one
   engine's memory, as in Phase 2.2.
   Send: Copy measurements.
9. **Idle network.**
   Do: with PCAPdroid capturing PhoneAgent only, leave PhoneAgent idle for 15 minutes (open, then in
   the background).
   Expect: no connection from PhoneAgent.
   Send: PCAPdroid's connection list for PhoneAgent, or "none".

### Next step

Wait for the retest. If it passes: the merge into `claude/phone-agent-ik31nz`, then Phase 3.

## Audit of the 1.0.23 sync and fix pass (2026-11-18)

A read-only security and privacy audit of `upstream-sync-1.0.23` at `4c38e44`, then a fix pass on
the same branch. Verdict of the audit: not yet mergeable (native telemetry in MediaPipe 1.2.0,
privacy docs that said the opposite). Nothing was pushed to `claude/phone-agent-ik31nz` or `main`,
no workflow file changed, and no run of the main branch was re-run.

### Seven earlier conclusions that were wrong

1. "No new host, nothing new connects by itself" and "MediaPipe's usage stats are replaced by a
   stub": wrong for MediaPipe 1.2.0, whose native library has its own Clearcut uploader. The sync
   review compared Kotlin and dex only.
2. "The chat microphone is removed" / "no microphone button": wrong. Only dictation is gone; Record
   audio clip, Audio Scribe and `RECORD_AUDIO` stay.
3. "The APK check proves none of the excluded code ships" and "exactly the approved permissions and
   intent filters": overstated; three changes got past it in real builds (below).
4. During the sync, a progress message said there would be seven stand-in files. There are six.
5. The audit's own first pass called the startup cancelling of non-download work (leftover Smart
   Album indexing) new in the sync. The main build does it too (`cancelAllWork()` at every start).
6. "A refused archive is deleted with what was unpacked": the files were, the folders stayed.
7. "Gradle and its plugins never see a secret": true for the environment of the Gradle steps only;
   the signing step shares the runner with the build.

### Findings and what was done

| # | Finding | Resolution | Commit |
|---|---|---|---|
| B1 | MediaPipe 1.2.0's `libmediapipe_tasks_jni.so`: Clearcut uploader to `https://play.googleapis.com/log` through `java.net`/`javax.net.ssl` over JNI; past the stub, the guard and the APK check | MediaPipe pinned to `tasks-vision` 1.0.0 / `tasks-retrieval` 1.1.0 (merged code builds, tests pass); the APK check scans every native library's strings against an allowlist | `b4c269c` |
| N3 | APK check passed a `<uses-permission-sdk-23>` permission, an extra https deep link on an approved filter, and a renamed copy of excluded code | Every permission element counts; filters compared whole and exactly; only allowed source sets; stand-in packages hold only stand-ins; no `android.speech` references; packaged manifest checked too; install and bundle run the check | `d4985df` |
| N5 | An extra-data archive in prefix mode replaced the model file (case 11); a 1000:1 entry was unpacked (17); a refusal left folders (21) | No entry may replace a file of the model or duplicate another (ignoring case); 100:1 cap above 1 MiB; per-entry declared sizes enforced; created folders removed; 21 hostile archives as regression tests | `c3cba18` |
| N6 | Closing a licence page restarted the download | It ends the pending download, drops the licence refusal, shows "Tap Download"; the next tap downloads | `d335de9` |
| N7 | AppAuth's redirect activity exported with a placeholder scheme | Removed from the manifest; login still refuses with the token message | `abc9521` |
| N9 | No final size check before rename | Known gap, recorded (per-file sizes aren't passed to the worker; list sizes not confirmed exact) | docs |
| B2 | Privacy docs contradicted the build | NETWORK, SECURITY, DECISIONS, UPSTREAM_SYNC, CLAUDE and this file corrected | docs |
| N1/N2 | Main branch's old workflow gives the signing passwords to the whole Gradle step (it ran once with them: run 27 attempt 2); the new one signs on the same runner as the build | Open, owner's decision (no workflow changes in this pass); documented as residual risk | — |
| N4 | Chat microphone and `RECORD_AUDIO` still in the build; Mobile Actions and Tiny Garden ask for it on open | Open, owner's decision (DECISIONS.md, "Open decisions") | — |
| N8, N10, N11 | Token kept in WorkManager's input data; leftover Smart Album work cancelled at start; upstream's manual-only workflows unpinned | Unchanged (pre-existing, low) | — |

### Native libraries: main build, sync with MediaPipe 1.2.0, sync with MediaPipe pinned

The rule's own scan of every native library in every ABI (each library is the same in all its
ABIs; LiteRT-LM ships arm64-v8a and x86_64 only). This shows what the files contain, not what the
code does at run time.

| Library | Main build | Sync, MediaPipe 1.2.0 | Sync, pinned (this pass) |
|---|---|---|---|
| `libmediapipe_tasks_jni.so` | 4 URLs (compiler string, OpenCV issue, 2 TFLite docs); hosts github.com, www.tensorflow.org, type.googleapis.com, google.golang.org; Java: `android/net/Uri` | 5 URLs incl. **`https://play.googleapis.com/log`**; Java: **`java/net/URL`, `URLConnection`, `HttpURLConnection`, `javax/net/ssl/HttpsURLConnection`, `SSLContext`, `SSLSocketFactory`, `KeyManager`, `TrustManager`, `android/net/TrafficStats`**, `android/net/Uri`; **34 Clearcut/playlog strings**; 44 findings fail the rule | same as main |
| `libsqlite_vector_store_jni.so` | compiler URL; type.googleapis.com, type.googleprod.com; `android/net/Uri`; 12 strings of TFLite's Play-services logger hooks (approved: inert without Play services' TFLite Java classes) | compiler URL; type.googleapis.com | same as main |
| `liblitertlm_jni.so` | 217 URLs: Dawn/WebGPU/Vulkan spec and Chromium bug links, TFLite docs, JSON Schema ids, compiler string; type.googleapis.com, a build host name | same | same |
| `libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`, `libicing.so`, `libimage_processing_util_jni.so`, `libsurface_util_jni.so` | compiler URL only | same | same |

The pinned ci build's 30 native libraries are byte-identical to the main build's.

### Measurements

- Tests: 172 before (159 app, 4 telemetry-stub, 9 build-logic), **210 after** (186 app, 4
  telemetry-stub, 20 build-logic), all passing. New: 21 hostile archives plus 2 (HostileArchives),
  licence page (1), login guard (3), native strings (5), permission elements, whole filters,
  speech references, packaged manifest, source sets and the redirect activity (6).
- Real builds of the three slips (sdk-23 permission, https filter on the approved AppAuth activity,
  renamed copy via `src/debug` and inside the stand-ins) now fail the APK check.
- APK (ci build): 225,216,907 bytes (published sync APK with MediaPipe 1.2.0) → 233,386,567 bytes
  locally with the pin (debug key; MediaPipe 1.1.0's vector store library is larger); the main
  build's was 227,030,113.

### Untestable without a phone

Whether MediaPipe 1.2.0's uploader ever sent anything (no such build is used any more); that
Scrapbook, Smart Album and Video Moment Finder work with MediaPipe 1.0.0/1.1.0 under the merged
1.0.23 code; the licence-page flow; that login refusal shows its message; everything Phone Agent
does; the idle network check.

### Retest list (Galaxy S25+), sync build from the `phoneagent-ci-sync` pre-release

1. **Update in place.** Do: download `PhoneAgent-ci.apk` from `phoneagent-ci-sync` and open it.
   Expect: it updates the installed PhoneAgent (no "App not installed"); the app shows
   1.0.23-phoneagent.1-ci; downloaded models, the accessibility service and the tile stay set up.
   Send: whether it updated in place and the models are still there.
2. **MediaPipe tiles.** Do: on Home, find Scrapbook, Smart Album and Video Moment Finder. Use
   Scrapbook's Magic touch on a photo, let Smart Album index and search for "dog", run one Video
   Moment Finder search (download their models first if needed). Expect: all three tiles are
   there (none was removed) and work, now on MediaPipe 1.0/1.1. If Smart Album reports a problem
   with an index made by an earlier build, clear it and index again. Send: which tiles work, and
   any error text.
3. **MediaPipe network check.** Do: with PCAPdroid capturing PhoneAgent only, repeat one action in
   each of the three tiles (models already downloaded). Expect: no PhoneAgent connection, in
   particular none to `play.googleapis.com`. Send: PCAPdroid's connection list, or "none".
4. **Licence-gated download.** Do: paste a Hugging Face read token in Settings if none is set. Tap
   Download on a gated model whose licence you haven't accepted on huggingface.co (for example
   Gemma3-1B-IT). On the licence sheet, open the licence page, accept the licence, close the page.
   Expect: the message "Licence page closed. Tap Download to download the model."; nothing
   downloads by itself; your next tap on Download downloads it. Send: whether anything started
   before your tap and whether the tap downloaded (or "no gated model left to try").
5. **AI Chat.** Do: AI Chat > Gemma-4-E4B, ask a short question. Expect: an answer; no dictation or
   read-aloud button; the config sheet has no Audio tab; the + menu still has Record audio clip
   (expected, an open decision). Send: anything that differs.
6. **A download started by tap.** Do: tap Download on a model you don't have, preferably a large
   one (step 7 uses it). Expect: nothing downloads until you tap; then it shows progress. Send:
   nothing unless it misbehaves.
7. **Airplane mode and Resume.** Do: about halfway, note the size, turn on airplane mode; once it
   has stopped, turn it off and wait two minutes without touching the app; then tap Resume. Expect:
   it stops within about a minute and shows as paused with Resume and Discard; it stays stopped
   when the network returns; after Resume it continues from about the noted size and finishes.
   Send: the noted size, the size while paused, the size a few seconds after Resume.
8. **Bologna task.** Do: Phone Agent on Gemma-4-E4B, task "When was the University of Bologna
   founded?". Expect: 1088 with "Evidence: verified". Send: Copy measurements, and Copy run log if
   it fails.
9. **Quick Settings tile.** Do: start "Who wrote The Name of the Rose?" from the tile. Expect: it
   runs on the tile model; the run log's first line names the model the tile asked for and the
   one that runs. Send: that first line.
10. **One engine loaded.** Do: open AI Chat on a model and send a message, then start a Phone Agent
    task. Expect: AI Chat's model is closed before Phone Agent loads its own; the measurements show
    one engine's memory. Send: Copy measurements.
11. **Idle network, 15 minutes.** Do: with PCAPdroid capturing PhoneAgent only, leave PhoneAgent
    idle for 15 minutes (open, then in the background). Expect: no connection from PhoneAgent.
    Send: the connection list, or "none".

### Next step

Wait for the owner's retest of the sync build; then the merge into `claude/phone-agent-ik31nz`
(bringing the new workflow with it) and the open decisions.

## Upstream sync 1.0.25 and LiteRT-LM 0.21.0 (2026-12-22)

Merge only: no Phase 3, no agent changes, no features of our own, the open audit findings not fixed.
Decisions, conflicts, what is left out, user data: `docs/DECISIONS.md`, "Upstream sync 1.0.25".
Report: draft pull request #1.

### What was merged

- Branch `upstream-sync-1.0.25` from `upstream-sync-1.0.23` at `65c67f8`. `540d700`: this branch
  publishes to its own pre-release, `phoneagent-ci-next`.
- `d7abf1c`: tag `1.0.25` (`f5f3ba33`), 124 upstream commits, 27 conflicts, still on LiteRT-LM 0.18.0.
- `c28b9cf`: upstream `main` at `8f9a716`, 2 commits, 1 conflict, LiteRT-LM 0.21.0. Nothing newer
  upstream.

### Privacy diff against the 1.0.23 sync APK

- **Permissions, exported components, intent filters, `<queries>`:** identical. The manifest gained 26
  optional native library names (`required="false"`): two OpenCL ones, the rest for MediaTek chips.
- **Dependencies:** LiteRT-LM 0.18.0 → 0.21.0, new `litert-api`, `litert-gpu`, `litert-ynnpack` 2.5.0;
  guava 33.3.1 → 33.5.0, failureaccess 1.0.2 → 1.0.3, j2objc-annotations 3.0.0 → 3.1, checker-qual
  gone; Compose BOM 2026.12.00. MediaPipe unchanged. No forbidden dependency.
- **Hosts:** none new in Kotlin, assets or dex that the app connects to.
- **Native libraries:** no socket or DNS import. New strings below.

### New native strings (approved by the owner, 2026-12-22)

The APK check stopped on these, so CI was red on the second merge until the owner had seen the list
and approved it. The allowlist entries match exactly these texts, each for one library; near misses
and the same text in another library are still refused (tested). None of the four
libraries can be left out: `liblitertlm_jni.so` doesn't load without `libLiteRt.so`.

| Library (every ABI it ships) | String | What it is and why it looks safe |
|---|---|---|
| `libLiteRt.so` | `https://www.tensorflow.org/lite/guide/ops_custom` | Help link inside a TensorFlow Lite error message. The same link is already approved for the old `liblitertlm_jni.so`, where this code used to live |
| `libLiteRt.so` | `https://www.tensorflow.org/lite/guide/ops_select` | Same |
| `libLiteRt.so` | `liub24.prod.google.com` | Name of the Google computer that built the file, left in a build path |
| `liblitert_jni.so` | `liub24.prod.google.com` | Same |
| `liblitertlm_jni.so` | `livj9.prod.google.com` | Same. The entry approved for 0.18.0 (`ugcvy23.prod.google.com`) is gone from the new file |
| `libLiteRt.so` | `N6tflite9telemetry17TelemetryProfilerE` | C++ class name of TensorFlow Lite's telemetry hook, an interface the host app may fill in |
| `libLiteRt.so` | `N6tflite9telemetry23TfLiteTelemetryProfilerE` | Same, its wrapper for C callers |
| `libLiteRt.so` | `TfLiteInterpreterOptionsSetTelemetryProfiler` | The function that registers such a hook. I decoded it (arm64): two instructions that store a pointer the caller passes in. No other library and no class in the APK names it, so no hook is ever registered |

### Measurements (cloud VM)

- Tests: 210 before (186 app, 4 telemetry-stub, 20 build-logic) → 221 after the first merge → **223**
  (198 app, 4, 21), none failing. New: the real chat tools with our confirmation in front of
  upstream's (6), skill hosts (4), the engine's API (2), refused manifest additions of 1.0.25 (1). With the
  approval: **225** (2 more rule tests: the approved strings, and near misses refused).
- APK (ci build, local): 233,386,395 bytes → 237,958,111 (first merge) → 251,427,533 (second, +7.7%).
- APK check on the first merge: passed. On the second: only the 8 strings above; passes since their
  approval.
- 209 source files and 17 assets left out, 28 stand-in classes.

### Untestable without a phone

Load time, speed and memory of the new engine on GPU and CPU (its GPU code is a new library); whether
the model's tool calls behave the same; updating in place and the first encrypted write; the new
prompts on screen; anything that needs a download; the idle network check.

### Follow-ups, not fixed here

- A model list saved by **Refresh model list** in an older build still wins over the bundled one, so
  the two dropped models stay listed until the list is refreshed or reset.
- Files of a model that is no longer listed stay on the phone with no button to delete them.

### Phone test list (Galaxy S25+), APK from the `phoneagent-ci-next` pre-release

1. **Update in place.** Do: before updating, open AI Chat and note one old chat's title and which
   models are downloaded. If you have DeepSeek-R1-Distill-Qwen-1.5B or Qwen2.5-1.5B-Instruct, delete
   them now (the new list no longer shows them, so their files would stay on the phone). Then download
   `PhoneAgent-ci.apk` from `phoneagent-ci-next` and open it. Expect: it updates the installed
   PhoneAgent (no "App not installed"); the app shows 1.0.25-phoneagent.1-ci; the old chat, the
   Hugging Face token, the downloaded Gemma 4 models, the accessibility service and the tile are still
   there. Send: anything that is missing.
2. **Encrypted data.** Do: AI Chat on Gemma-4-E4B, ask a short question. Force-stop the app, open it
   again and look at the chat list. Expect: the old chats and the new one are listed and open. Send:
   yes or no. (From here on, don't install an older build over this one.)
3. **First load and speed.** Do: in Phone Agent run "When was the University of Bologna founded?" on
   Gemma-4-E4B, twice. Expect: 1088 with "Evidence: verified" both times. The first load may take
   longer than before. Send: Copy measurements for both runs, and Copy run log if one fails.
4. **The other model.** Do: the same task once on Gemma-4-E2B. Expect: 1088. Send: Copy measurements.
5. **CPU.** Do: in AI Chat's model settings switch Gemma-4-E2B to CPU, ask one question, switch back to
   GPU, ask again. Expect: answers both times, no crash. Send: roughly how long each answer took.
6. **Quick Settings tile.** Do: start "Who wrote The Name of the Rose?" from the tile. Expect: it runs
   on the tile model. Send: the run log's first line.
7. **One engine loaded.** Do: open AI Chat on Gemma-4-E2B and send a message, then start a Phone Agent
   task on Gemma-4-E4B. Expect: the chat's model is closed first; the measurements show one engine's memory. Send:
   Copy measurements.
8. **Stop during an answer.** Do: start a Phone Agent task and tap Stop while the model is thinking;
   do that three times. Start one more, open PhoneAgent, swipe Back and open Phone Agent with the
   other model. Then in AI Chat ask for a long story and leave the chat while it writes. Expect: no
   crash; the run you switched away from ends and says that another model was opened. Send: how many
   times it crashed, if at all, and the reason that run shows.
9. **Agent Chat tool calls.** Do: Agent Chat, ask "What is the hash of hello?", then ask it to add a
   calendar event for tomorrow at 10. Expect: the hash comes from the calculate-hash skill; the event
   asks **Allow once** before anything opens, and one question is enough. Send: what it asked and
   whether the answer took noticeably longer than before.
10. **Calendar read.** Do: Agent Chat, "What is on my calendar today?". Allow it. Then ask for a
    Wikipedia lookup in the same chat, with that skill's Allow network on. Expect: PhoneAgent asks
    before reading, and before the network skill runs. Send: the prompts you saw, in order.
11. **Your own skills.** Do: if you imported any skill, open the skill list. Expect: your skills and
    their secrets are there; one whose name looks like another skill's now ends in "-2" and is switched
    off; data a skill's page had saved starts empty. Send: what is missing, or "no imported skills".
12. **Mobile Actions and Tiny Garden.** Do: turn on the flashlight in Mobile Actions, plant one seed in
    Tiny Garden. Expect: both work. Send: any error text.
13. **MediaPipe tiles.** Do: Scrapbook's Magic touch on one photo, a Smart Album search, one Video
    Moment Finder search. Expect: all three work. Send: any error text.
14. **Download by tap.** Do: tap Download on a model you don't have, turn airplane mode on halfway, off
    again, wait two minutes, then tap Resume. Expect: it stays paused until you tap, then finishes.
    Send: only if it misbehaves.
15. **Nothing left out shows up.** Do: look through Home, AI Chat and the model settings. Expect: no
    Decision Lab, no Photo Check, no dictation or read-aloud button, no Audio tab. Send: anything you
    find.
16. **Links don't open the app.** Do: in Firefox, open `https://developers.google.com/edge/gallery/open`.
    Expect: it stays in Firefox. Send: only if PhoneAgent opens or is offered.
17. **Idle network, 15 minutes.** Do: with PCAPdroid capturing PhoneAgent only, leave PhoneAgent idle
    for 15 minutes (open, then in the background). Expect: no connection from PhoneAgent. Send: the
    connection list, or "none".
18. **Stop while a skill runs.** Do: Agent Chat, turn on Allow network for query-wikipedia, ask for a
    Wikipedia summary, allow it and tap Stop while the skill is running. Wait ten seconds. Then open
    History and tap New chat, twice in a row, and ask something else. Expect: nothing more appears
    after Stop, no question pops up, the screen never freezes and the new chat answers. Send: what
    appeared after Stop, if anything.
19. **A task from the tile while the chat asks.** Do: Agent Chat on Gemma-4-E4B, "What is on my calendar
    today?", and leave the question open. Start a task from the Quick Settings tile. Afterwards go back
    to Agent Chat. Expect: the task starts within a few seconds and its Stop works; the old question is
    gone. Send: only if it hangs or the question is still there.
20. **Our own links.** Do: download a small model, close PhoneAgent (swipe it away) when it is finished
    and tap the notification. Expect: PhoneAgent opens on that model or on the model manager. Send:
    only if it opens somewhere else.

### Audit of the merge, before it was installed (2026-12-22)

Nine independent reviews of the merged code, a second reviewer for every serious finding, and two
more for the fixes. Fixed, each with a test: Stop, New chat and leaving while a chat tool runs; a
freeze when Stop met a reset; unloading or switching Phone Agent's model during a run; stored chats
and logins after a keystore error; custom skills with look-alike names; intents MainActivity keeps;
and five small ones. What and why: `docs/DECISIONS.md`, "Audit of the merge". Test steps 7, 8 and 11
changed and 18 to 20 are new.

- Tests: 225 → **280** (253 app, 4 telemetry-stub, 23 build-logic), none failing. The new ones were checked to fail without the fixes.
- Guard and APK check: pass, nothing added to the allowlist.

### Next step

The owner's phone test.
