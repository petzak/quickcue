# QuickCue

A private, on-device meeting teleprompter for Android. It sits beside your laptop, shows three
glanceable cards (Ask This Next, Watch Out, Live Truth) and keeps everything on the phone.

Plan: `docs/quickcue_implementation_plan.md`.

## Status

- **Milestone 1 (done):** launchpad, About Me, live cards from typed or pasted notes, Ask Privately,
  Claude provider with encrypted bring-your-own key, saved meeting summary.
- **Milestone 2 (done):** microphone foreground service that keeps listening with the screen off;
  desk audio cut at pauses into ~25 s pieces and transcribed by Gemini with speaker labels; live
  captions with Android's speech recognizer; the meeting saved as a WAV on the phone; speaker names
  and words correctable from the transcript during the meeting, with words the transcriber was
  unsure of highlighted for confirmation and attendee names from the brief as one-tap labels.
- **0.3.0 (fixes from the first phone test):** Cues, Transcript and Chat are full pages you swipe
  between; a "to review" list of unnamed speakers and doubted words; Claude re-reads speaker labels
  from the flow of the conversation after each correction and about once a minute; the chat saves
  notes to self, applies corrections and skips questions; Finish waits for the last audio to be
  transcribed and catches up faster when behind; smart stop after long silence or a time limit;
  email and share from the summary. Database schema 2 (migration from 1 is tested).
- **0.3.1:** Personal mode for casual conversations or thinking out loud; the recording-consent
  prompt is removed at the owner's request (single-user app, one-party-consent state).
- **0.3.2:** meeting types renamed to Project, Team, Group, 1:1 and Personal; a "Record now" button
  and app-icon shortcut that start recording with no type or brief and let the AI work out the
  kind of conversation.
- **0.3.3:** three types (Project, Professional, Personal) with Auto when none is picked, switchable
  from the live top bar; one Start button plus a small Quick start; Personal sessions never send
  About Me; the AI can retire a Watch Out the meeting settled (shown as "Settled"); words left
  unconfirmed are listed on the summary; an API cost estimate per meeting on the summary, from the
  token counts each API returns. Database schema 3.
- **0.4.0:** the recording is copied to a folder the user can reach (default `Recordings/QuickCue`,
  or one picked in Settings) under a name typed at Finish, as a compressed M4A with the WAV as the
  fallback; Play, Save and Share on any meeting's summary; the home screen can list every meeting.
  Reads the structured brief: likely speakers as one-tap names, the file-name line as the recording
  name, the goals section shown on the Cues page and kept out of shared copies. Speaker rules
  tightened (an unsure voice stays "Speaker N"; a listed name is never proof), the ledger keeps
  certainty as spoken, and shared notes carry an audio coverage line. Database schema 4.
- **0.5.0:** three paces for a recorded meeting, picked at the start and switchable from the live
  top bar next to the type. Live is the behavior so far. On demand records and transcribes in
  ~90 s pieces and calls Claude only on Refresh, a Chat message, and one wrap-up at Finish (the
  default for Personal); a long unread stretch is read in parts, and the summary can run a wrap-up
  that did not finish. Record only keeps the recording and its copy and sends nothing to Gemini or
  Claude, so it needs no Gemini key. Claude work is routed by job ("Smart picks", the default):
  speaker names on Haiku 5.5, live cues on Sonnet 5.5, anything the user asked for on Opus 5.5;
  "One model" keeps the old behavior. Shared recordings keep their `.m4a` ending, the meeting limit
  goes up to 8 hours, the recording's header is kept current while recording, and the live top bar
  holds its shape on narrow screens. Database schema 5.
- **Milestone 3:** search across meetings; whole-recording re-transcription after the meeting; more
  transcription and AI providers.

## Build

Needs JDK 17+ and the Android SDK (platform 35, build-tools 35).

    ./gradlew :app:assembleDebug          # APK in app/build/outputs/apk/debug/
    ./gradlew :app:testDebugUnitTest      # logic tests + screen smoke tests
    ./gradlew :app:lintDebug

Screen smoke tests save screenshots to `app/build/outputs/roborazzi/`.

Every build is signed with `quickcue-debug.keystore` (a throwaway test key kept in the repo) so a
new APK installs over the previous one without losing data.

## Layout

- `MeetingEngine.kt`: runs a meeting. Stores notes, decides when to call the AI, applies the answer.
- `ai/Strategist.kt`: prompts, the response schema, and the ledger merge rules.
- `ai/ClaudeClient.kt`: Anthropic Messages API over HTTPS.
- `data/`: Room database and encrypted settings.
- `ui/`: Compose screens.
