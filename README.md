# QuickCue

A private, on-device meeting teleprompter for Android. It sits beside your laptop, shows three
glanceable cards (Ask This Next, Watch Out, Live Truth) and keeps everything on the phone.

Plan: `docs/quickcue_implementation_plan.md`.

## Status

- **Milestone 1 (done):** launchpad, About Me, live cards from typed or pasted notes, Ask Privately,
  Claude provider with encrypted bring-your-own key, saved meeting summary.
- **Milestone 2:** microphone foreground service with audio chunking, on-device speech-to-text,
  local recording.
- **Milestone 3:** vault with playback, search and file export; Gemini and OpenAI providers.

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
