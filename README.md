# Pocket Botwin V2

A local-first Android workspace for notes, plans, conversations and health records, with optional connections to services you run yourself.

<img src="assets/screenshot.png" width="360" alt="Pocket Botwin V2 Home screen showing a sample conversation and a schedule card in the offline demo">

*Home in the isolated debug demo. The conversation and schedule are sample data.*

## Features

- **Plan your day.** Write notes, organize lists, keep contacts and calendar events, and pick up a saved draft after reopening the app.
- **Bring your own assistant.** Connect a self-hosted Hermes agent or a compatible direct chat provider. Configure speech independently for dictation, transcription and playback.
- **Work with images and meetings.** Review captured content before sharing it, send selected images to your own OCR and translation services, and record meetings you choose to keep.
- **Track workouts and readings.** Start with two sample exercises and a routine, create your own workouts, or pair supported hardware for health and breathing measurements.
- **Connect the rest of your lab.** Read saved news editions, manage shopping lists, control supported Govee lights, receive files or browse a compatible password vault. Each integration has its own setup.

## Requirements

Use **JDK 21**, Android SDK platform **37.0**, Build Tools **36.0.0**, and Android SDK Platform Tools for `adb`. The repository includes the Gradle wrapper. Run the app on Android **10 (API 29)** or later. Python **3.11+** is needed only for the optional companion services.

## Quick start

1. Clone this repository using its **Code** menu, or download and extract the source ZIP. Open a terminal in the folder containing `gradlew`.
2. Point `JAVA_HOME` at JDK 21 and `ANDROID_HOME` at your SDK. Connect one USB-debugging device or start one emulator.
3. Build, install and open the debug app.

   ```sh
   ./gradlew --dependency-verification strict :app:assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   adb shell am start -n com.pocketbotwin.app.debug/com.pocketbotwin.app.MainActivity
   ```

4. Choose **Start locally**, open **Notes**, and save a note. You can use local records without an account, a server, an API key or an environment file.

On Windows, use `gradlew.bat` in place of `./gradlew`.

## Configuration

Start in **Settings**. All service addresses are optional. The examples below are placeholders.

| Setting | What to supply | Example |
|---|---|---|
| AI connection | Display label, connection mode and HTTPS base. Direct mode takes a model ID, Dots takes a Dot ID, and Hermes accepts an optional operator profile. Enter the credential for that service. | `Home assistant` at `https://chat.example` |
| Service addresses → News | A compatible news edition API base | `https://news.example` |
| Service addresses → OCR | An OCR API base | `https://ocr.example` |
| Service addresses → Translation | A text translation API base | `https://translate.example` |
| OCR and translation keys | The separate credentials issued by the two model services | Enter each key on the phone |
| Voice & meetings | Speech input/output routes. For remote routes, enter the base URL, supported model or voice, and service credential as applicable. | Whisper-compatible base at `https://speech.example/v1` |
| Other connections | Use the dedicated controls for shared records, Shopping, Lights, Vault, Transfer, Health, phone cooperation or sync. | A Transfer server supplies an HTTPS base, inbox ID and scoped bearer. |

**Desktop and developer settings.** The Android app reads its settings on the phone. The optional desktop transfer sender reads exported shell variables. The fixture variables below are only for the corresponding opt-in tests. [Environment template](.env.example)

| Variable | Purpose | Example or source |
|---|---|---|
| `ARCHIVE_TRANSFER_API_URL` | Transfer sender's HTTPS API base, including its mount | `https://transfer.example/phone-transfer/v1` |
| `ARCHIVE_TRANSFER_API_KEY` | Sender's scoped bearer credential | Supply privately from your credential manager |
| `NEWS_FIXTURE_PATH` | Local edition JSON for the News decoder test | `fixtures/edition.json` |
| `POCKETBOTWIN_HISTORY_FIXTURES` | Directory of ring history decoder fixtures | `fixtures/ring-history/` |
| `POCKETBOTWIN_OVERNIGHT_CAPTURE` | Binary capture for optional ring replay tests | `fixtures/overnight.bin` |
| `POCKET_COMPANION_HANDOFF` | Private configuration for the optional companion integration test | `private/companion.private.json` |
| `POCKET_SKILLS_CAPTURE` | Local skills catalog response for the decoder test | `fixtures/skills.json` |
| `POCKET_SLEEP_MODEL_FIXTURES` | Directory of prepared model test inputs | `fixtures/sleep/` |
| `JAVA_HOME` | JDK installation directory | Your JDK 21 directory |
| `ANDROID_HOME` | Android SDK directory | Your SDK installation |
| `GRADLE_USER_HOME` | Optional Gradle cache location | `~/.gradle` on Unix |

## Connect your lab

For a first connection, open **Settings → AI connection**, choose a mode, give the profile a recognizable name and enter the HTTPS base supplied by your server. Use the connection test, review the result, save the profile and select it for Home. Configure Voice separately if you want remote speech.

For shared records across devices, deploy the optional Python sync companion with its own SQLite database and device authorization file. Put its loopback listener behind an HTTPS reverse proxy, then choose the records and permissions on the phone. The separate phone bridge handles scoped requests for user review.

## Build and distribution

The quick start builds an installable debug APK. Use the same wrapper to build the release variant.

```sh
./gradlew --dependency-verification strict :app:assembleRelease
```

The default release output is `app/build/outputs/apk/release/app-release-unsigned.apk`. Sign it with a maintainer-controlled Android signing key before distribution. Release uses `com.pocketbotwin.app` and debug uses `com.pocketbotwin.app.debug`, so the two can be installed side by side.

## Security and recovery

Enter Android service credentials on the phone. The app protects credential records with Android Keystore and binds them to their configured destination. Keep private configuration files, signing keys and populated environment files out of Git. The repository ignores `.env`, `*.private.json`, `*.jks` and `*.keystore`.

Use **Settings → Data & recovery** to export supported records. The recovery file contains readable personal content. Store it somewhere you trust. Credentials, media bytes and remote run permissions are excluded, so connections need to be set up again on a new device.

## Project structure

```text
app/        Android entry points, navigation and feature wiring
feature/    User-facing screens and their local storage
core/       Shared models, contracts, networking, security and UI
runtime/    Chat, phone cooperation and sync coordination
adapter/    Provider and device implementations
companion/  Optional Python sync server and phone bridge
contracts/  Versioned schemas and fixtures
scripts/    Build checks, test utilities and desktop transfer sender
```

## Contributing

Issues and pull requests are welcome. Include steps to reproduce a bug or a small example of the workflow you want to improve. Contributions are accepted under the same project license.

## License

Pocket Botwin V2 is source-available under the **PolyForm Noncommercial License 1.0.0**. You may use, modify and share it for purposes permitted by the license, including noncommercial personal and hobby projects. Selling the software or using it commercially requires separate permission. For commercial licensing, open an issue addressed to **BotwinDOTTokyo LLC and Prof. M. Botwin**. [Full license and required notice](LICENSE)

Bundled third-party fonts carry their own notices. [Font license](LICENSE)
