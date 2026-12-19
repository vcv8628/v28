# ProtoAI (floating on-screen AI assistant)

Floating ✦ bubble over any app, a multi-page camera scanner and a tiny Code Lab. Powered by Gemini (`gemini-3.5-flash-lite`).

**Bubble (one screenshot per tap):** Solve / Explain, Summarize, Translate, Chat, Debug code, Document, Look (camera) and
🎤 Speak a command (say "translate", "summarize", "solve", "debug", "study sheet"... or any question about the screen).
Answers are selectable: press and hold a word, then drag the handles to copy any part. Copy, 🔊 Listen, 💬 More (continue as a chat),
and one **📦 Create file** button: PDF, Word, PowerPoint, HTML, Markdown, Text or a ZIP of everything.
After a few seconds idle (Settings > Auto-hide) the bubble shrinks to a thin bar on the screen edge. Tap it to bring it back.

**Chat (in the app and floating):** continuous conversation with memory of the thread. 🎤 voice input (Android's speech dialog,
no mic permission), 📎 attach photos, PDF, Word, PowerPoint, text or code files (floating chat also has 📸 attach the current screen).
Share a file or text from any app to ProtoAI to open it in Chat.

**Assist (⚡):** say or type a small task ("email the attached file to my teacher", "alarm 6:30 tomorrow", "meeting Friday 4 pm").
AI prepares it and opens Gmail / Clock / Calendar / Messages / Maps; you tap Send or Save. Uses the Google account already signed in
inside those apps (no sign-in or extra permission inside ProtoAI).

**Camera extras:** lens "Code → run" reads code from a photo and opens it in Code Lab, already running. Photos can be saved to
Pictures/ProtoAI (manual button, or Settings > Camera storage for automatic).

**Quick Settings tiles:** swipe down, edit tiles, add "ProtoAI" (toggle), "Agent Voice" (start/stop) and "Code Lab".

**v5 additions**
- **Smart sidebar:** when the bubble auto-hides it becomes a thin edge handle. Tap it or swipe it inward and a sidebar of app-style tiles slides out
  (drag the handle up/down to move it; tap outside to close; the ✦ tile brings the bubble back).
- **Live assist (🎧):** hands-free voice conversation. It listens, thinks, speaks, then listens again. Say "stop" to end. Needs the microphone permission (asked once).
- **Agent (🤖):** tells ProtoAI to operate another app for you ("open WhatsApp and message Mom: I'll be late"). Voice-started tasks show a 1.5-second start prompt with Start now, Cancel and Edit actions. It uses Android's Accessibility service,
  which YOU switch on (Settings > Accessibility > ProtoAI control; on Android 13+ first allow restricted settings: Settings > Apps > ProtoAI > ⋮ > Allow restricted settings).
  A bar on screen shows each step with a Stop button; it asks before sending, paying or deleting, never types passwords and refuses banking/payment apps.
- **Google account (Settings):** send email directly through the Gmail API, with attachments, plus "send automatically". One-time setup:
  1) console.cloud.google.com > new project > enable **Gmail API**; 2) OAuth consent screen: External, add your own Google account as a **test user**;
  3) Credentials > Create OAuth client ID > type **Android**, package `com.screenai.assistant`, SHA-1 `4C:3C:3F:A6:2D:03:E3:22:21:2D:97:A3:A3:86:45:96:16:47:5B:20`
  Then tap Connect Google in Settings. Settings displays the SHA-1 of the signing certificate for the installed build. The optional Web OAuth Client ID field is only for requesting a server authorization code; it does not replace the Android OAuth client registration. In "Testing" mode Google may ask you to reconnect about every 7 days.
- **Routines:** save a prepared set of Assist actions under a name and load it with one tap.
- **Code Lab:** 12 languages (C, C++, Java, Python, JavaScript, Go, Rust, Kotlin, C#, PHP, Ruby, Bash) plus HTML. Photo "Code → run" detects the language.
- **Chat:** quick refine chips after each answer (Simpler, More detail, Example, Shorter, Quiz me).
- **Widget:** smaller and semi-transparent.

**Widget:** long-press the home screen > Widgets > ProtoAI to add home-screen controls for Voice Agent and the last saved Agent macro.

**v6 additions**
- **Personal Brain:** import PDFs (Gemini text extraction), TXT, Markdown and code files; paste notes; tag sources; and save Chat or Library answers. Content is stored locally in SQLite and chunked into overlapping passages with an indexed keyword lookup. Turn on "Use My Knowledge" in Chat, Assist or Live to retrieve relevant passages and include their source titles in Gemini context. A Personal AI Profile lets you set teaching preferences. This is local keyword retrieval, not model fine-tuning or vector-embedding search.
- **Agent controls:** configurable 10–50 step runs (default 35), step progress, pause/resume, repeated-action and unchanged-screen recovery, notification STOP AGENT action, and optional Volume Down emergency stop.
- **Fast Agent launch:** floating Agent launcher with typed or voice tasks, Agent Voice Quick Settings tile, widget Voice Agent button, and app shortcuts for Agent Voice, Personal Brain and Screen Assist. If Accessibility is not enabled, the task is carried into Agent settings and starts after the service becomes available.
- **Saved Agent macros and prompt templates:** save/re-run frequent Agent goals and create reusable custom prompts for Chat and Assist in Settings.
- **Library quick history:** search, favorite, save clipboard text, send entries to Personal Brain, and re-export entries as documents.

**Themes:** Settings > Appearance (6 palettes, Auto/Light/Dark). Floating panels can be Solid or Glass (translucent, adjustable
opacity; background blur on Android 12+ devices that support it).

**Camera (Look):** back or front camera or a gallery photo. Single photo or **Multi-page** (up to 12). Lenses: Describe, Read text,
Identify, Homework, Translate, Scan to doc, Notes, Study sheet, Ask. Save the raw photos as one PDF or Word file, or let AI
compile all pages into one document.

**Code Lab:** Python and C run on a free online compiler (Judge0, Piston as backup); HTML previews on the phone.
Offline error finder (brackets, quotes, missing `:` / `;`, unclosed HTML tags), AI "Fix" and AI "Write code".

**Library:** answers kept on the phone only (switch off in Settings).

Permissions: Internet, Display over other apps, Camera (asked when you open Look), Notifications (optional).
No SMS, calls, contacts, notification access or Gmail.

## Build the APK without a PC

### Option A — ZipToApk (ziptoapk.in)
1. Upload this zip on ziptoapk.in and let it push to your GitHub.
2. Open the repo → **Actions** → latest run → download the `app-debug.apk` artifact.
(The project includes the Gradle wrapper and a standard layout, so ZipToApk can build it as-is.)

### Option B — your own GitHub repo
1. Create a repo, upload the *contents* of this folder.
2. Add `.github/workflows/build.yml` (provided separately next to this zip).
3. Optional: Settings → Secrets → Actions → `GEMINI_API_KEY` to bake your key into the APK
   (anyone with the APK could extract it — better to paste the key inside the app instead).
4. Actions → run → download `app-debug.apk`.

### Option C — Android Studio
Open the folder → Sync → Build → Build APK(s). Output: `app/build/outputs/apk/debug/app-debug.apk`.

## Install notes
- This app has a new package (`com.screenai.assistant`). Uninstall the old "AI Assistant" app first.
- Debug APKs are not from the Play Store, so Play Protect may warn. Tap **More details → Install anyway**.
  The app asks for very few permissions, which is the best way to avoid flags, but no one can guarantee it.
- If something crashes, reopen ProtoAI: the last crash report is shown on the home screen (Copy it and share).

## Model
Default `gemini-3.5-flash-lite` (editable in Settings). The app falls back to `gemini-3.5-flash` if a model is unavailable.

## v7 (Batch 1): Phase 0 + Feature #42 + Features #1-#9

Nothing here has been compiled or run on a phone. Static checks only (brace balance, imports, manifest classes, XML). If the build fails, send the build log.

- **Sidebar fix:** fixed 84dp column, 10dp padding, centred 26sp icons, labels 10sp / one line / ellipsized. The old window wrapped its content and clipped the labels.
- **Auto-build (Code Lab):** 🚀 plans, writes, lints (`Linter`), runs (`CodeRunner`), then feeds lint errors / stderr back to Gemini. Up to 3 repair rounds; the last attempt is always executed.
- **#42 Self-Mutating App (🧬 Evolve):** say or type "make floating buttons larger and purple when I'm coding" (bubble menu > More > Evolve, Code Lab card, or shake). Gemini returns clamped settings (sizes, colours, panel width, prompt style) that are saved in Prefs and hot-reload the bubble and sidebar. It never loads or runs generated code. Undo / Reset available.
- **#1 Time-Travel (⏪ Rewind):** records on-screen text every N seconds (off by default, encrypted, skips banking apps and password screens). Ask "what was that recipe?" or scrub the timeline. 📸 Snap saves a screenshot caption.
- **#2 Instant API Bridge (🌉):** turns the list/table on screen into rows, copies it as tab-separated text, and can have the Agent paste it into Sheets or Notes.
- **#3 X-Ray (🛡):** circles dark patterns (pre-ticked add-ons, hidden fees, fake timers). Can untick them or tap the decline button for you.
- **#4 Guide (🧭):** circles where to tap, step by step, and speaks the instruction. You do the tapping. Works on this phone only; guiding someone else's phone would need a relay server.
- **#5 Reader / Remix (📖 / 🈯):** clean reading view of the page, and translate-in-place overlay.
- **#6 Game HUD (🎮):** analyses a screenshot and draws suggested moves. Needs Android's screen-capture consent each time. Suggestions come from an AI model, not a game engine; don't use it in rated online matches.
- **#7 Vibe-to-App (✨):** describe a tiny tool; it opens as a sandboxed floating window (no network, no file access).
- **#8 Negotiator (🤝):** the Agent in support-chat / form mode using your profile and notes. Asks before the first message and before any final submit, payment or delete.
- **#9 Pinboard (📌):** notes pinned to an app appear when you open it. Object pins use visual matching through Gemini, not ARCore.

Not included in this zip: the unfinished v6 work (new Google sign-in, Brain redesign, SideCfg).
If the signing key differs from your installed copy, uninstall the old app once. Play Protect may warn about accessibility apps: choose "Install anyway".

## v8.1: Hybrid Cloud + local GGUF AI (3-tier model loader)

Nothing here has been compiled with Gradle or run on a phone. The C++ bridge was syntax-checked against llama.cpp b6000 and llama.cpp itself was built on a PC with these CMake options.

- **No APK bloat:** no model in `assets/` or `res/`. Pick up to 3 `.gguf` files in Settings > Local Offline Models (Storage Access Framework, persistable permission). They are opened with `openFileDescriptor(...).detachFd()` and read in place through `/proc/self/fd/N`.
  Slots: General `Qwen2.5-1.5B-Instruct-Q4_K_M.gguf`, Coder `Qwen2.5-Coder-1.5B-Instruct-Q4_K_M.gguf`, Fast `gemma-3-1b-it-Q4_K_M.gguf`.
- **Engine:** `app/src/main/cpp` (CMake + JNI). llama.cpp tag b7990 is downloaded and compiled during the Gradle build (needs internet and git on the builder, which GitHub Actions has). arm64-v8a only, CPU (NEON, ARMv8.2 dot-product). No Vulkan.
- **One model at a time:** `LocalEngine` unloads the current model (frees the native context and closes the file descriptor) before loading another, and when you go back to Gemini.
- **RAM guard:** 1.5B model needs > 2.1 GB free; 1.5 to 2.1 GB falls back to the Fast 1B model; below 1.5 GB it aborts with a message.
- **`AiRouter`:** modes Cloud, Local General, Local Coder, Local Fast, Auto. Every AI call in the app goes through it. Offline in Auto (or with Auto-fallback on) it switches to local (Code Lab and Auto-build use Coder, control and chat use General) and unloads the local model when the internet returns.
- **Voice/text commands** are caught before any model runs: "switch to local AI", "go offline", "switch to local coder", "use Gemma", "go global", "enable auto mode", "which AI is active".
- **Offline context:** local models never get screenshots. They get a compact accessibility list (top 40 elements, with ids and centre coordinates, about 1,000 tokens) and short JSON prompts (`tap`, `type`, `scroll`, `back`, `home`, `open_app`, `reply`).
- Honest limits: 1B-1.5B models are weak at multi-step phone control and long answers, and they can't read images. Needs ProtoAI control switched on for screen questions offline. Gemini-only features that depend on pictures (Game HUD, image translate, Look) will not work offline.

**v8.1 loader (fixes "llama.cpp could not read that model file"):** tier 1 real path (checked with `canRead()` and the "GGUF" magic bytes), tier 2 an open `ParcelFileDescriptor` held until `unload()` and passed as `/proc/self/fd/N`, tier 3 in native code: mmap first, then `use_mmap=false`. Failures name the path, FD and llama.cpp's own message and are logged under `ProtoAI_LocalLLM`. Settings has an "Allow all-files access" button and "Scan /protoAI/models". llama.cpp b6000 supports `qwen2` and `gemma3`.

## v9: faster local AI, instant commands, hands-free "Hey Proto"

Nothing here has been compiled with Gradle or run on a phone. Kotlin files were checked for balanced brackets, imports and XML validity only; the C++ was syntax-checked against llama.cpp b6000. If the build fails, send the Gradle log.

- **Instant commands (no AI):** `FastPath` runs back, home, quick settings, notifications, recents, flashlight, volume, scrolling, "open <app>" and "tap <label>" straight from Kotlin. Mobile data, Wi-Fi and Bluetooth open the system panel and tap the switch through Accessibility. That last part is best-effort: some phones label the switch differently and you may have to tap it yourself. Anything that sends, pays or deletes still goes through the confirming agent loop.
- **Local agent loop:** screen control prefers Fast (Gemma 1B), then General. Prompt is a one-line JSON schema, the screen is the top 15 elements (about 250 tokens), temperature 0.1, generation stops as soon as the JSON object closes, and each step has a 6 second timeout. Deviations from the request: `n_ctx` stays 2048 (chat needs it; agent prompts are tiny so speed is unchanged) and agent `max_tokens` is 64 so a `type` action with text fits.
- **Offline Screen / Solve / Summary / Translate / Assist:** read the screen as accessibility text (no screenshot). Assist opens its own window, so the screen text is captured just before it opens (cached 3 minutes).
- **Smart voice routing:** "open / tap / click / scroll / turn on / go back / type / send / search for / enable / disable..." go to the Agent. "what / who / why / explain / summarize / write code..." go to chat. Say "switch to agent mode", "switch to chat mode" or "switch to auto mode" to force it (also in Settings > Hands-free voice).
- **Hands-free wake listening:** on by default while the floating assistant runs; toggle in Settings and in the sidebar (Wake tile). Say "Hey Proto" (then your command), or "Proto turn on mobile data", "Proto go global", "Proto what's on my screen". It restarts quietly after silence, pauses while the screen is off, while the app is speaking and while Live/Voice screens use the mic, and prefers on-device recognition when offline. Needs the microphone permission; the service now declares the microphone foreground type. Costs: Android's mic indicator stays on, some battery, and some phones play a small listening sound. Speech recognition quality depends on Google's recognizer.
- **Fallback:** the network callback (validated internet) plus request errors (no host, timeout, IO error, HTTP 5xx) move the current and later requests to a local model for 90 seconds or until validated internet returns, then the local model is unloaded and Gemini resumes.
- **Sidebar:** fixed-width window, 180 ms decelerate slide on a hardware layer, no flicker at the edge. First tile Bubble, second Global/Local (tap toggles, long-press cycles local models), then Wake on/off.
- **Settings > Local Offline Models:** each model shows "Loaded in RAM (~N GB)" or "Unloaded (Ready)" with Load (unloads any other model first) and Unload buttons.
- 1B models are fast but can pick the wrong element; say "go global" for hard multi-step tasks.

## v10: scheduled unattended agent + Jarvis mode

Not compiled with Gradle or run on a phone: only bracket/XML checks were possible. Send the Gradle log if the build fails.

**Scheduled agent** (Settings > Scheduled agent). `sched/ScheduledAgentManager` sets `setExactAndAllowWhileIdle`; `AlarmReceiver` re-arms the next alarm and starts `ScheduledRunService` (specialUse|microphone, falls back to specialUse because Android 14 blocks a microphone-type service started from an alarm). `ScheduledRunner` runs: wake screen (`WakeActivity` + full-screen notification + screen wake lock) > swipe-unlock > mobile data ON (Quick Settings, `ControlService.setMobileDataNative`) > load local AI > open the app, type the prompt, press Send > poll every 2 s until "Stop" is gone and the text is stable twice > ALWAYS: dismiss the app from Recents, data OFF, `LocalEngine.unload()`, lock screen. Helpers live in `control/ControlAutomation.kt`.
Limits: needs a Swipe lock screen (a PIN/pattern/fingerprint can't be bypassed by any app, the run stops with a message); the data toggle and Recents swipe depend on each phone maker's wording and layout; the Claude app's input/Send nodes are found by their accessibility labels, so an app update can break it (the local AI is the fallback helper); after updating the app, switch the ProtoAI control accessibility service off and on once (it now declares gestures).

**Jarvis mode** (sidebar "Jarvis" tile, or say "start Jarvis mode"). Continuous listening inside the floating service (no mic button). Listening pauses while TTS speaks and resumes about 300 ms after; silence/busy/timeout errors restart silently. "Jarvis stop" / "cancel" abort the phone task; tapping the orb while it speaks or acts interrupts instantly (the mic is off during speech on purpose, to avoid echo, so voice barge-in works while it is acting, not while it is talking). Questions get 1-2 spoken sentences with markdown stripped; actions are confirmed aloud, run through the Agent and reported at the end. The orb shows Listening / Thinking / Acting / Speaking. Live assist got the same 300 ms resume, cancel phrase and tap-to-interrupt.

## v11: authentic Jarvis voice, half-duplex audio, manual model switching, universal scheduler with PIN unlock

Not compiled with Gradle or run on a phone; only bracket/XML checks were possible. Send the Gradle log if the build fails.

- **Voice clips:** the clips live in `app/src/main/assets/jarvis_voice/` (`openpeon.json`, `sounds/*.mp3`, plus the pack's LICENSE). The pack is by FlynnCruse, licensed **CC BY-NC-4.0**: credit is shown in Settings, and non-commercial use only. The pack contains 66 clips (not 67); `JarvisSoundboard` reads the folder at runtime so any count works. It plays shuffled, never repeating a clip until the category is used up. `playAndAwait()` returns when the clip has finished.
- **Half-duplex:** every sound goes through one queue. The recogniser is destroyed before the clip or speech, and reopened 350 ms after it ends. Jarvis ignores anything heard while audio is queued.
- **Jarvis speaks only:** start-up clip, acknowledge clip when a task starts, complete/error clip when it ends, an input-needed clip when the agent asks Allow/Skip (say "yes" or "no"), and short in-character answers. "Speak status messages" is off by default and the old "Gemini online / back online / switching" announcements are gone. Tap the orb or say "Jarvis stop"/"cancel" to interrupt; three rapid interrupts get the spam clip. Low RAM (<900 MB) or battery (<10%) plays the resource clip.
- **Wake listening is OFF by default.** Turn it on in Settings (it then listens for "Jarvis", "Hey Jarvis", "Jarvis turn on", and still "Proto ..."). Or tap Jarvis in the floating menu. Voice is British male where installed (pitch 0.86, rate 1.04) when the phone language is English.
- **Manual model switching only:** no automatic switching on network changes. The retired Auto mode is mapped to Gemini. "Retry a failed request locally" is an opt-in, off by default, and never changes your selection. Say "Jarvis, switch to Gemini", "use local model", "switch to coder".
- **Scheduler:** "Run an instruction" mode runs any instruction through the Agent (optional target app); "Type into the app" mode opens the app, types and sends. Unattended runs pre-approve plain Send taps and always refuse payment/delete taps.
- **PIN unlock:** Settings > Scheduled agent > Lock screen PIN. The PIN is encrypted with the Android Keystore. Unlock reads the keypad through accessibility, falls back to the learned positions ("Calibrate & test" locks the phone and records them), then to a standard layout. One attempt per run. Patterns and fingerprints can't be automated, and some ROMs hide the keypad from accessibility.
- **Mobile data ON/OFF:** Quick Settings tile, Android 14 Internet sheet, dual-SIM (the Wi-Fi switch is never touched; every mobile-data switch is switched off, or the first on), the "Turn off mobile data?" confirm, then verified with ConnectivityManager with one retry. Wording differs between phone makers, so this stays best-effort.

## v12: realme UI / ColorOS fixes
- **Lock screen / PIN:** `WakeActivity` is portrait-only, wakes the screen and finishes after 400 ms so it never covers the PIN pad. `ControlService` then waits 500 ms, swipes up (80%→25%, 250 ms), waits 600 ms and taps the PIN. Overlays (agent bar/chip, floating bubble, sidebar, Jarvis pill) are hidden before locking.
- **Mobile data:** reads the real switch (`Settings.Global` `mobile_data<subId>`, no permission) first and returns at once if it already matches; otherwise opens Quick Settings, expands the full grid, finds the Mobile data / Internet tile, handles the Internet sheet and the "Turn off" confirmation, goes Home, waits 1.5 s, verifies and retries once.
- **Emoji:** non-ASCII text or a refused SET_TEXT is pasted through the clipboard (`proto_input`); your clipboard is restored.
- **Mic beep:** system and notification streams are muted just before listening and restored 350 ms after the recogniser is ready (1.5 s failsafe). The recogniser is closed before any clip/TTS; a 6 s watchdog rebuilds a stalled recogniser.
- **Voice:** "Jarvis", "Jarvis wake up", "wake yourself up", "Jarvis turn on yourself", "Jarvis are you listening", "are you there Jarvis" start Jarvis, or (when already on) get a clip or a dry reply. First launch defaults to Local General (Qwen 2.5 1.5B, else Gemma 3 1B); never Gemini automatically. Spoken model names: Qwen / Qwen Coder / Gemma / local / go global.
- **Step viewer:** Settings > Hands-free voice > "Show live agent steps popup" (off by default). Off = a tiny pulsing "⚡ Step n" chip; tap for the list; it vanishes when the task ends.
- Not compiled in the sandbox. Toggle the accessibility service off/on after updating. ColorOS wording/layout varies, and muting can be blocked under Do Not Disturb.

## v13 (v2.0 upgrade): 7-step scheduled lifecycle + dark glass UI
- **Lifecycle** (`ScheduledRunner`): 1 wake (verified, retried once), 2 unlock (swipe 82%→22%/200 ms, PIN keypad or alphanumeric password, one retry), 3 data ON only if Wi-Fi isn't validated (`FastPath.setMobileData`, SIM pref, local-AI fallback), 4 `NetState.waitForInternetReady` then `AiRouter.forceCloudForScheduledTask`, task inside a 120 s watchdog, 5-7 always in `finally { NonCancellable }`: close apps via Recents, data OFF (3 verified tries, alert notification if still on), run log + overlays hidden + lock.
- `GeminiClient`: 2 extra tries (1 s, 2 s) on UnknownHost/Connect/Timeout.
- Run log: Prefs (`RunLog`), shown in the Scheduled agent card's "Last Run Log" drawer.
- **UI**: `Cyber` tokens, `glassCard`, `StatusChip`, `PrimaryButton`, `TonalButton`, `SectionHeader`; dark-only theme (Electric Cyan default); new dashboard, readiness card, scheduler card, local model cards with RAM bar, chat code blocks, agent step timeline, overlay restyle with edge-snap animation, widget.
- Not compiled in the sandbox. Re-toggle the accessibility service after updating.

## v14 (v3.0 upgrade): live Jarvis, voice scheduling, 4-tier self-healing agent, safety guard, pill, Light/Dark
- **Jarvis voice:** live TTS (`Locale.UK`, offline en-GB voice preferred, pitch 0.94, rate 1.03) replaces the MP3 loops; the bundled clips are an opt-in switch in Settings. Recogniser and wake listener stay paused while speaking plus 300 ms; tap the Jarvis pill text to interrupt.
- **Voice routing:** `VoiceRouting.intent` -> `SCHEDULE_TASK` (extracts taskPrompt/hour/minute/repeat via the selected brain, falls back to an offline parser, arms an exact alarm, refreshes the scheduler card, speaks the confirmation), `EXECUTE_NOW` (agent), `CONVERSE_OR_INSPECT` (chat). Classification itself is rule-based; only the schedule extraction calls a model.
- **Scheduler:** Once / Daily / Weekdays / Interval modes. Mobile data: HOME, 400 ms, swipe from the top-right status bar (x 85%, y 10 px -> 45%, 250 ms) so XOS App Drawer Search never opens; tile matched by label / carrier name (`simOperatorName`) / network type / position next to Wi-Fi, state read from checked / selected / stateDescription, tapped only if different; SIM 1/2 dialog and "Turn off" confirmation handled; local Qwen healer after 2 misses. Close = HOME only. Lock after hiding the pill + 800 ms.
- **4-tier healer** (`control/SelfHeal.kt`, agent loop): 1 exact text/description, 2 resource-id / parent / centre tap, 3 messaging Send guarantee (no `done` until Send is tapped and the box clears), 4 vision recovery (`takeScreenshot` + `ImageOptimizer` + Gemini `tap_xy`; cloud only). `control_service.xml` now has `canTakeScreenshot`.
- **Sensitive guard:** Pay / Pay again / Send money / UPI / Proceed to pay / Place order / Buy now / Delete / Remove / Clear all / Uninstall / ₹ / $ need "Approve Once" or "Cancel" (tap or say yes/no; Jarvis asks aloud). Settings toggle "Auto-approve sensitive actions" (default OFF). Unattended runs refuse them unless it is on. Banking apps stay blocked.
- **Service safety:** accessibility callbacks and gestures are wrapped in try/catch, `onInterrupt` no longer stops a scheduled run, no `disableSelf()`.
- **UI:** 36 dp frosted pulsing pill (agent + Jarvis) with Step n/m, stop button, tap to expand, hops away from tap points. Tool tiles use `heightIn(min)` and `maxLines = 2`. Real Light (#F5F7FA / #FFFFFF / #0F172A / #E2E8F0) and Dark (#0B0D12 / #141821 / #F1F5F9) schemes, Auto follows the phone.
- Not compiled in the sandbox. Toggle the accessibility service off/on after updating (new screenshot capability).

## v15 (v4.1 upgrade): Qwen 3.5 4B, staged model loading, British Jarvis, Recents close
- **llama.cpp is now pinned to tag b7990** (first tag with the `qwen35` architecture, PR #19468 / fc0fe4004; the old b6000 cannot read Qwen 3.5). The JNI bridge was syntax-checked against b7990's headers. The first Gradle build downloads it again (needs internet).
- **Four local slots:** Smart (Qwen 3.5 4B, ~2.8 GB, matches `qwen3.5` / `qwen3_5` / a Qwen file with `4b`), General (Qwen 2.5 1.5B), Coder, Fast (Gemma 1B). "Scan /protoAI/models" binds all four; "Local Smart" is a mode and a voice command ("switch to smart AI", "use Qwen 3.5").
- **Loading:** the chosen .gguf is staged to `filesDir/active_model.gguf` (a different model's cached copy is deleted first; an identical one is reused so reloads don't copy gigabytes), checked for the GGUF header and size, then loaded with `n_ctx 2048, n_batch 256, n_threads 6, use_mmap false, use_mlock false, n_gpu_layers 0`. The old direct-path / file-descriptor tiers remain as fallbacks. Real llama.cpp errors are shown. The previous model is freed and `System.gc()` runs before any load. Below 2.7 GB free RAM, loading Qwen 3.5 4B asks "Load Anyway" / "Cancel". `LocalEngine` is a process-wide object (also reachable as `ScreenAIApp.engine`), so the model stays loaded across Settings / Chat.
- **ChatML + no-think:** Qwen prompts are built as ChatML in the native layer (Qwen 3.5's Jinja template isn't supported by llama.cpp's built-in list). Qwen 3.5 gets an empty `<think></think>` block, JSON/routing calls also get `/no_think`, and any stray `<think>` text is stripped before display, speech or JSON parsing.
- **Jarvis:** en-GB voice (prefers `en-gb-x-rjs-local` / `en-gb-x-gbd-local`), pitch 0.92, rate 1.02, "Download UK Voice" button when none is installed; mic stays closed 450 ms after speech; a heard utterance of fewer than two words (noise/silence) is ignored silently; the stock "hit a wall" / "didn't work, sir" / "Good to have you back" lines are gone. Voice scheduling extracts `{"intent","task","hour","minute","repeat","targetPackage"}`; the target app is opened directly with `getLaunchIntentForPackage` before the agent starts.
- **Step 5:** HOME (400 ms) -> RECENTS (750 ms) -> "Clear all" (label scan, else tap x 50% y 88%) or fling the card (x 50%, y 58% -> 8%, 180 ms, verified, one retry) -> HOME (400 ms).
- Part 4 of the request file was cut off after its first heading; the sensitive-action guard, Settings toggle, pill and Light/Dark themes from v3.0 are unchanged and were re-checked.
- Not compiled in the sandbox.

## v16 (v5.1 upgrade): Neural Arc UI, zero-copy mmap, turbo agent, granular safety toggles
- **Neural Arc** (`overlay/NeuralArc.kt`): 6dp curved edge spine (cyan = Gemini, emerald = local GGUF, pulsing violet/amber = Jarvis). Tap = command fan; swipe inward = Jarvis; swipe up = Solve screen; swipe down = Cloud <-> Local (1 s pill); touch-and-hold then drag = move along the edge (side and height remembered). The fan has the Brain Hub (tap = switch brain, hold = all tools), Jarvis / Agent / Vision / Mini-Chat / Lock nodes (hold Lock = Guard on), and a live transcript ticker (tap = all tools). Mini-Chat is a draggable 280x320dp card.
- Agent pill is 34dp ("Step n/m • Gemini") and hops to the opposite corner in 150 ms before a tap that would land under it.
- **Zero-copy loading**: models open in place with mmap (no mlock, CPU only); staged copy is used only if the in-place open fails. n_ctx 2048, n_batch 512, 6 threads, flash attention (retries with AUTO).
- Turbo agent loop (150 ms UI polling), 720px / JPEG 65 screenshots, `type_and_send` action.
- Settings > Jarvis & Agent Automation: eight toggles; payments, deletions and system changes ask (aloud and on screen) unless their toggle is on.
- Step 5 now opens Recents while the target app is still in front, then Clear all / fling, then Home.

## v17 (v7.5 upgrade): crash-proof Neural Command OS + Floating & Sidebar Studio
- **Crash fix**: inside the spine/fan views `handler` was `View.getHandler()` (null while unattached). NeuralArc now uses one `mainHandler`, wraps every WindowManager call and touch handler in try/catch, starts animators only when attached, and cancels everything on detach and in `destroy()`.
- Surfaces: A edge spine (gestures configurable), B Command Matrix Deck (brain switcher, RAM, settings, core modes, all sidebar tools, transcript ticker, app-aware smart chip), C classic bubble (drag to the bottom ✕ to dock) with a 290x340dp mini workspace, D 32dp auto-dodging task pill.
- Settings > Floating assistant: textures, spine size, scale, opacity, glow, dock edge, idle dim, haptics, animation feel, gesture mapping, show/pin tools, reset, live preview.
- Storage: leftover `.gguf` copies in filesDir/cacheDir are purged at every start; "Free Cached Storage" button in Settings.

## v18 (v12 round, versionCode 14 / "2.3")
Models: Qwen 3.5 4B slot removed; added Qwen 3.5 2B / 0.8B and LiquidAI LFM2.5 2.6B / 1.2B Instruct (Q4_K_M). Old 4B binding is forgotten at start.
Speed: native build forced to -O3 -DNDEBUG (+armv8.2-a dotprod/fp16) even for debug, OpenMP off, 4 threads, batch/ubatch 512, flash-attn auto,
system-prompt KV reuse (longest-common-prefix + state snapshot for hybrid models), shorter local system prompts, capped local output tokens.
Floating UI: OverlayMode (BUBBLE, GRID, MINI_WORKSPACE, DIAL, HIDDEN) so only one overlay shows at a time; solid dark popup cards with a dim scrim;
quieter accents; scrollable Mini-workspace chips with edge fade; Copy code/math + Pin on answers; NEW Fluid Watch Dial (Studio > Overlay style:
Classic / Watch Dial / Hybrid); Studio gained accent presets, hub size, deck width, corner radius, haptic strength, auto-collapse, dial radius/slices/gap/labels
and per-surface tool lists (Classic grid, Mini chips, Dial ring).
Settings: top tabs (General, Permissions, Local AI, Floating UI, Agents & Voice, Advanced) and a "Grant All Permissions" guide with live Granted/Missing badges.
