# QuickCue — Your Quiet Pocket Strategist

QuickCue is a discreet, local-first Android meeting teleprompter built to sit beside your work laptop without ever joining a call as a bot. It listens from your desk, applies your personal context and chosen meeting vibe, surfaces three glanceable live signal cards readable from two feet away, and saves a private on-device archive of audio and self-correcting accountability notes you can export in one tap.

---

## User Review & Critical Decisions

> [!IMPORTANT]
> Your Phase 1 choices are locked into this design below. Please review two practical platform notes (Claude audio handling and Android mic sharing) before approving so there are no surprises when you test QuickCue on your phone.

- **Confirmed — App Identity**: Named **QuickCue**, styled to **follow your phone's system light and dark theme** automatically (with an optional manual override in Settings for low-glare dark desk use).
- **Confirmed — AI Providers (BYOK)**: You bring your own API keys in Settings for **Google Gemini**, **OpenAI**, and/or **Anthropic Claude**, and switch active providers anytime. Keys are encrypted on-device with Android Keystore and never leave your phone except when calling the provider you chose.
- **Confirmed — Dual Room Desk Listening**: Supports **both** listening engines with a 1-tap toggle before starting a meeting:
  1. **Desk Audio Chunking (20–30s intervals)** — captures a continuous local audio recording and analyzes rolling segments for high accuracy on laptop speakers and multi-voice rooms.
  2. **Live On-Device Speech-to-Text + Periodic AI Analysis** — streams instant live captions on-device and sends text deltas to your chosen AI provider every 20–30 seconds.
- **Platform Note — Claude Audio & Mic Sharing**:
  - *Claude*: Anthropic's Messages API accepts text rather than raw audio files. When **Claude** is selected, QuickCue defaults to **Live On-Device Speech-to-Text** (or pairs with your OpenAI Whisper key if configured) so Claude works seamlessly without errors.
  - *Android Microphone Sharing*: In **Desk Audio Chunking** mode, full local audio recording is always captured cleanly. In **Live On-Device Speech-to-Text** mode, Android's speech recognizer claims exclusive microphone access on many devices, so QuickCue runs transcript-first in that mode and clearly shows a status pill indicating whether audio recording is active.
- **Platform Note — Local Audio Format**: Recordings are saved locally as standard `.m4a` (AAC) or `.wav` (depending on device encoder support) for reliable built-in playback, AI transcription, and clean 1-tap export alongside `.md`, `.txt`, and `.json`.

---

## 1. Overview & Core Concept

- **What It Does**: Turns your Android phone into a calm, zero-bot meeting strategist sitting next to your work laptop. Before a call, you optionally pick a Meeting Vibe and drop in a Markdown brief; during the call, the screen stays awake and displays only three high-contrast glanceable cards while keeping the verbatim transcript tucked away; after the call, everything is stored locally on your device for playback and 1-tap export.
- **Target Audience / Persona**: Busy individual contributors, tech leads, product managers, and executives on back-to-back calls who want real-time strategic prompts and clean accountability tracking without installing software on their work computer or announcing a recording bot to the room.
- **Key Value**: Replaces noisy post-meeting transcript walls with **in-the-moment leverage** (what to ask right now, what risk just surfaced, and what was actually agreed—auto-corrected if someone backtracks 15 minutes later).

---

## 2. User Experience & Visual Design

### Key User Flows

```
┌─────────────────────────┐      ┌──────────────────────────────┐      ┌─────────────────────────┐
│  1. LAUNCHPAD (30 sec)  │      │  2. LIVE DESK TELEPROMPTER   │      │  3. PRIVATE VAULT       │
│  • About Me Card (once) │      │  • 💡 ASK THIS NEXT (1–2 Qs) │      │  • Audio Player         │
│  • Meeting Vibe chip    │ ───► │  • 🚨 WATCH OUT (quiet idle) │ ───► │  • Self-Corrected Ledger│
│  • Optional .md Brief   │      │  • ✅ LIVE TRUTH (rewrites)  │      │  • 1-Tap Export:        │
│  • Provider + Mic Mode  │      │  • Bottom: "Ask Privately"   │      │    .md / .txt / .json   │
│  • [ Start Listening ]  │      │  • 1-Tap: Verbatim Drawer    │      │    + Audio File         │
└─────────────────────────┘      └──────────────────────────────┘      └─────────────────────────┘
```

1. **First-Run & "About Me" Setup**: On launch, a lightweight readiness strip prompts you to add at least one AI key in Settings and fill out your **About Me** card (Role, Active Projects, Manager/Stakeholders, Personal Goals & Red Lines). Includes a **1-tap "Copy Prompt for Work AI"** button and **Import `.md`/`.txt`** picker so setup takes under a minute.
2. **Pre-Meeting Launchpad**: Pick a **Meeting Vibe** (`Exec Visibility`, `Project Delivery`, or `Dynamic 1-on-1`), optionally paste or import a `.md` meeting brief, confirm your **AI Provider** and **Listening Engine** (`Desk Audio Chunking` or `Live Speech`), and tap **Start Listening**. A concise consent reminder appears before the first recording.
3. **Live Desk Teleprompter (Two-Device Optimized)**:
   - Screen stays awake automatically (`Keep Screen On`) and defaults to large, effortless typography with an instant **XL Distance Text** toggle for reading from two feet away.
   - **Card 1 — Ask This Next**: Displays 1–2 crisp, ready-to-say questions matched to your Vibe. Tap to mark a question asked (smoothly clears it so fresh ones rotate in), or tap **Refresh** to nudge the AI immediately.
   - **Card 2 — Watch Out**: Stays compact and calm (`All clear`) until a red line, deadline slip, or hidden risk is detected. When triggered, it expands with a soft coral pulse, names the risk, and suggests a calm counter-question.
   - **Card 3 — Live Truth (Self-Correcting Ledger)**: Organizes live takeaways into three scannable buckets: **Decisions Made**, **What I Promised**, and **What Others Promised Me**. When someone changes their mind later in the call, the original line updates in place with a muted strikethrough of the old wording and an `Updated` pill—so your ledger never contradicts itself.
   - **Discreet Bottom Bar**: Type a private mid-call question (*"Ask Privately..."*) to open a quiet answer sheet grounded in the live transcript and your brief. A single top-bar pill opens the **Verbatim Transcript** drawer (which also includes a silent **Type/Paste Note** fallback for testing or mic-free moments).
4. **Post-Meeting Vault & 1-Tap Export**: Tapping **Finish** stops capture, finalizes the local audio file, runs one final ledger reconciliation pass if needed, and opens the saved meeting record in your **Private Vault**. From any archived meeting you can replay audio with a scrub bar, edit or check off commitments, search past calls, or export cleanly via Android's share sheet / save picker as **Markdown (`.md`)**, **Plain Text (`.txt`)**, **JSON (`.json`)**, or **Audio**.

### Visual Identity & Theme

- **Aesthetic Direction**: **Calm Executive Teleprompter** — restrained editorial geometry, high signal-to-noise contrast, and zero decorative clutter so your eye lands directly on the next question in under a second.
- **Color Palette & Adaptive System Mood** *(follows device Light/Dark theme automatically, with optional manual override)*:
  - **Calm Desk Dark** (blends discreetly beside a work laptop): Deep Obsidian Slate background (`#0E1116`), Elevated Graphite cards (`#171C24`), subtle hairline dividers (`#262D38`), Crisp Ice White primary copy (`#F3F5F8`). Signal accents: Warm Amber (`#F5A623`) for **Ask This Next**, Muted Coral (`#F05A5B`) for **Watch Out**, Sage Mint (`#3DD68C`) for **Live Truth**.
  - **Warm Paper Light** (crisp legibility in bright offices): Alabaster Paper background (`#F7F5F0`), Pure White cards (`#FFFFFF`), Warm Stone borders (`#E4DFD5`), Deep Ink primary copy (`#16191D`). Signal accents: Deep Ochre (`#B36B00`) for **Ask This Next**, Crimson Rust (`#C63535`) for **Watch Out**, Deep Emerald (`#158053`) for **Live Truth**.
- **Typography & Hierarchy**:
  - **Display & Card Signals**: `Space Grotesk` (bundled locally) — crisp geometric legibility at distance.
  - **Body & Teleprompter Prompts**: `Plus Jakarta Sans` (bundled locally) — generous x-height, sized at `18sp–22sp` in Teleprompter XL mode.
  - **Timers, Timestamps & Status Pills**: `JetBrains Mono` (bundled locally) — tabular clarity for elapsed time, chunk sync status, and revision tags.
- **Component Styling & Adaptive Two-Device Layout**:
  - Material Design 3 surfaces with tonal separation, 20dp rounded cards, generous 16–20dp spacing, and 48dp+ touch targets across every control.
  - **Phone Portrait**: Single-column prioritized stack (Ask This Next on top -> Watch Out compact/alert strip -> Live Truth scrollable ledger -> pinned Ask Privately bar).
  - **Landscape / Tablet Desk Stand (`Medium` / `Expanded` width)**: Automatic two-pane teleprompter (Left pane: **Ask This Next** + **Watch Out**; Right pane: **Live Truth** ledger) and side `NavigationRail` on main tabs.
- **Interactive Feedback & Motion**: Subtle breathing audio-level bar while listening, spring card height transitions (`<300ms`) when Watch Out alerts expand or Live Truth items revise in place, calm loading shimmers during AI sync, clear empty-state guidance, and actionable error banners if an API key is missing, rate-limited, or offline.

---

## 3. Key Product Decisions & Trade-Offs

- **Decision 1 — Local-Only Privacy Architecture (Room + App-Private Audio)**
  - *Chosen Approach*: Store all profiles, briefs, live ledgers, transcripts, and audio files strictly on-device using Room SQLite and app-private storage, with Android cloud auto-backup explicitly disabled for keys and recordings.
  - *Why*: Meets the core promise of a private personal strategist with zero work-IT exposure, zero cloud account friction, and full offline access to past briefs and audio.
  - *Alternatives Considered*: Cloud sync (Firestore) was intentionally skipped to honor strict local-only privacy.
- **Decision 2 — Encrypted On-Device BYOK Multi-Provider Layer**
  - *Chosen Approach*: Encrypt user-entered Gemini, OpenAI, and Claude keys using Android Keystore (`AES-256-GCM`) in local DataStore, with a unified structured-JSON strategy adapter and editable model IDs + **Test Connection** button per provider.
  - *Why*: Lets you choose your preferred provider and billing tier without locking QuickCue to hardcoded keys or stale model versions, while keeping credentials protected at rest.
  - *Alternatives Considered*: Bundling keys in app build config was rejected because APK keys can be extracted and would prevent safe end-user switching.
- **Decision 3 — Foreground Microphone Service + Dual Listening Engines**
  - *Chosen Approach*: Run **Desk Audio Chunking** inside an Android-compliant `microphone` foreground service (`AudioRecord` -> continuous local audio file + 20–30s rolling chunks) alongside an optional **Live On-Device Speech-to-Text** (`SpeechRecognizer`) engine and manual text fallback.
  - *Why*: Prevents Android from killing audio capture when the screen dims or another app briefly takes focus, handles distant laptop speakers accurately in Chunking mode, and still unlocks instant captions + native Claude support in Live Speech mode.
- **Decision 4 — Key Risk Safeguards**
  - *Recording Consent & Legal Risk*: Includes a clear pre-recording consent reminder so you remember local two-party consent laws and workplace rules.
  - *API Cost & Latency Risk*: Uses configurable chunk intervals (default 25s), trims silence before sending audio chunks so quiet pauses don't burn tokens, and enforces timeouts with clear retry/error banners.
  - *AI Accuracy & Prompt Injection Risk*: Labels AI guidance as decision support, preserves exact verbatim transcripts one tap away for verification, and isolates spoken transcripts + imported `.md` briefs inside strict untrusted-data boundaries in prompts.

---

## 4. Technical Architecture & Data Strategy *(Technical Reference)*

### System & Component Architecture

```
┌──────────────────────────────────────────────────────────────────────────────┐
│                        JETPACK COMPOSE UI (Material 3)                       │
│  ┌──────────────┐  ┌──────────────────────────┐  ┌────────────┐  ┌────────┐  │
│  │ Launchpad    │  │ Live Desk Teleprompter   │  │ Private    │  │Settings│  │
│  │ • About Me   │  │ • Ask This Next Card     │  │ Vault      │  │ • BYOK │  │
│  │ • Vibe/Brief │  │ • Watch Out Alert Card   │  │ • Audio    │  │ • Mode │  │
│  │ • Start CTA  │  │ • Live Truth Ledger      │  │ • Export   │  │ • Test │  │
│  └──────┬───────┘  │ • Ask Privately / Drawer │  └─────┬──────┘  └────┬───┘  │
└─────────┼──────────┴────────────┬──────────────────────┼──────────────┼──────┘
          │                       │                      │              │
          ▼                       ▼                      ▼              ▼
┌──────────────────────────────────────────────────────────────────────────────┐
│                     MVVM VIEWMODELS (StateFlow / Coroutines)                 │
│  LaunchpadViewModel  │  LiveMeetingViewModel  │  VaultViewModel  │ SettingsVM│
└─────────┬───────────────────────┼──────────────────────┬──────────────┬──────┘
          │                       │                      │              │
          ▼                       ▼                      ▼              ▼
┌────────────────────┐  ┌──────────────────────┐  ┌────────────┐  ┌────────────┐
│ Audio & Speech     │  │ Unified Strategist   │  │ Local Data │  │ Key Vault  │
│ Engine             │  │ AI Client (OkHttp)   │  │ Layer      │  │            │
│ • Mic Foreground   │  │ • Gemini REST        │  │ • Room DB  │  │ • Android  │
│   Service          │  │ • OpenAI Whisper+GPT │  │ • Local    │  │   Keystore │
│ • AudioRecord +    │  │ • Anthropic Claude   │  │   Audio    │  │   AES-GCM  │
│   Silence Gate     │  │ • Strict JSON Parser │  │ • SAF/Share│  │ • DataStore│
│ • SpeechRecognizer │  │   (Live Truth Diffs) │  │   Exporter │  │   Prefs    │
└────────────────────┘  └──────────────────────┘  └────────────┘  └────────────┘
```

### Data Model & State

- **AboutMeProfile (Room singleton)**: `role`, `activeProjects`, `managerAndStakeholders`, `personalGoals`, `redLines`, `rawMarkdown`, `updatedAt`.
- **MeetingSession (Room entity)**: `id`, `title`, `vibe` (`EXEC_VISIBILITY`, `PROJECT_DELIVERY`, `DYNAMIC_1ON1`), `briefMarkdown`, `providerUsed`, `captureMode`, `startedAt`, `endedAt`, `audioFilePath`, `status` (`ACTIVE`, `COMPLETED`).
- **LiveTruthItem (Room entity, linked to session)**: `id`, `sessionId`, `stableKey` (used by AI to revise an earlier entry in place), `category` (`DECISION`, `MY_PROMISE`, `OTHERS_PROMISE`), `text`, `previousText` (non-null when revised live), `owner`, `dueDate`, `isCompleted`, `updatedAt`.
- **SignalItem (Room entity, linked to session)**: `id`, `sessionId`, `type` (`ASK_NEXT`, `WATCH_OUT`), `title`, `detail`, `suggestedCounter`, `isDismissed`, `createdAt`.
- **TranscriptSegment & PrivateQaEntry (Room entities, linked to session)**: Timestamped verbatim lines and private mid-call question/answer pairs.
- **SecurePreferences (Keystore + DataStore)**: Encrypted API keys for Gemini, OpenAI, and Claude; active provider; editable model names; default listening engine; chunk cadence; theme mode; Keep Screen On & XL Text preferences.

### Interactive Component & State Mapping

- **Launchpad & About Me Flow**: Editing About Me or importing a `.md`/`.txt` file via SAF (`OpenDocument`) validates non-empty text and persists immediately to Room; selecting a Vibe chip and optional Brief builds a `MeetingConfig` passed into `LiveMeetingViewModel` when starting a session.
- **Live Listening & Signal Sync Flow**:
  - Tapping **Start Listening** checks `RECORD_AUDIO` (and `POST_NOTIFICATIONS` on Android 13+) via Compose runtime permission launchers. If denied, offers immediate Settings shortcut or silent manual-note mode without crashing.
  - In **Desk Audio Chunking**, the foreground service streams PCM audio to the local session recording file while emitting chunk buffers every 20–30s (skipping silent chunks via RMS amplitude check). In **Live Speech**, `SpeechRecognizer` appends live text segments and flushes deltas every 20–30s.
  - Each AI sync cycle sends `(AboutMe + Vibe + Brief + Current Live Truth IDs + New Audio/Transcript Delta)` and parses a strict JSON response containing `transcriptText`, `askNext[]`, `watchOut[]`, and `ledgerOperations[]` (`ADD` or `REVISE` by `stableKey`), mutating Room so the 3 Compose cards animate smoothly with zero flicker.
- **Mid-Call User Actions**: Dismissing an Ask Next prompt or Watch Out alert marks it dismissed in Room; tapping any Live Truth entry opens an inline edit/complete dialog; submitting a prompt in **Ask Privately** invokes the active AI provider with full session context and streams/shows the concise reply; tapping **Finish** cleanly stops audio capture, closes the recording file, marks the session `COMPLETED`, and navigates to its Vault detail view.
- **Vault & Export Flow**: Selecting an archived meeting loads its audio file into `MediaPlayer` for play/pause/seek playback and renders the full structured brief. Tapping **Export `.md`**, **Export `.txt`**, **Export `.json`**, or **Export Audio** generates clean formatted output via `FileProvider` Share Sheet or SAF `CreateDocument` (zero broad storage permissions required).
- **Settings & Key Validation Flow**: Entering an API key encrypts and saves it immediately; tapping **Test Key** fires a lightweight live request to that provider and updates an inline status chip (`Connected` or exact error message).

### Security & Platform Compliance Highlights

- **Zero-Permission File I/O**: Uses Android Storage Access Framework (`OpenDocument`, `CreateDocument`) and `FileProvider` for all `.md` imports and `.md`/`.txt`/`.json`/audio exports—no broad storage permissions declared.
- **On-Device Key Protection**: API keys are encrypted via Android Keystore AES-256-GCM, excluded from OS cloud backups (`backup_rules.xml` & `data_extraction_rules.xml`), and never written to Logcat.
- **Prompt & Network Safety**: All provider requests use HTTPS to official endpoints only, enforce explicit request timeouts, and wrap meeting transcripts/briefs in untrusted-content boundaries so spoken text cannot hijack strategist instructions.
