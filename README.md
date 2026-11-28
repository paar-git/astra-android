# Astra for Android

Android (and Android Auto) client for Astra, the owner's personal AI assistant. Astra's brain
runs on the owner's VPS (Node queue API in front of the Hermes agent). The phone does two things:

1. **Talks to Astra**: chat with text or push-to-talk, using the same memory and personality as
   WhatsApp. Replies are spoken in her real voice (`/api/assistant/speech`) and fall back to
   Android TextToSpeech.
2. **Acts as a device** like the PC: it heartbeats a tool catalog, long-polls tasks and runs phone
   tools (media, navigation, apps), so Astra can command the phone.

Kotlin, Jetpack Compose, minSdk 26, targetSdk 35. UI in English and Hebrew (RTL), following the
system language. Astra refers to herself in the feminine; the owner is addressed in the masculine.

## Install

Every push to `main` publishes a GitHub Release with a release-signed APK:

```sh
gh release download --repo paar-git/astra-android --pattern 'astra-android-*.apk'   # latest
gh release download v0.1.12 --repo paar-git/astra-android --pattern '*.apk'         # a specific build
```

PR builds attach the APK as the `astra-android-apk` workflow artifact
(`gh run download <run-id> --repo paar-git/astra-android -n astra-android-apk`).

Sideload with `adb install -r astra-android-*.apk` or open the file on the phone.

## First run

1. Enter the server address (default `https://181.214.214.64`, HTTPS only) and a device name.
2. Tap **Send code to WhatsApp**, then enter the 6-digit code Astra sends you.
3. In **Settings > Phone access**, grant what you want Astra to use:
   - **Notification access**: required for media control / now playing (Spotify etc.) and for
     the opt-in notification reading tool.
   - **Display over other apps**: lets `navigate`, `open_app`, `open_url` and `play_music`
     start screens from the background. Without it Astra posts a "tap to open" notification and
     reports the task as `uncertain`.
   - **Notifications** (Android 13+), **Microphone** (push-to-talk), **Battery optimization**
     (exclude Astra so the link survives in the background).
4. Optional toggles: start on boot, let Astra read notifications (off by default), spoken replies.

## What's in the app

| Area | Implementation |
| --- | --- |
| Pairing | `POST /api/pair/start`, `/api/pair/finish`. Token stored AES-GCM encrypted with an Android Keystore key (`KeystoreTokenStore`), never logged, excluded from backups. 401/403 on any authenticated call = revoked: the service stops and the re-pair screen appears. |
| Chat | `POST /api/assistant/runs`, poll `GET /api/assistant/runs/{id}` every second, `POST .../stop` on the stop button, history from `GET /api/assistant/history`. Push-to-talk via `SpeechRecognizer` (he-IL or en-US). |
| Voice | `POST /api/assistant/speech` (MP3, `MediaPlayer`); 501/404/offline falls back to on-device TTS (Hebrew voice chosen when the text is Hebrew). |
| Device link | `AgentService`, foreground service type `specialUse` (justified in the manifest: it must stay up for hours and start at boot, which `dataSync` cannot on Android 15). Heartbeat every 20 s, `POST /api/device/claim` long poll (25 s), `start` / `renew` every 30 s / `complete`, inbox poll every 30 s. Exponential backoff when offline (20 s up to 5 min), woken early when the network returns. |
| Emergency stop | `claim` returning `blocked:"emergencyStop"` stops task execution and shows "Astra is stopped". Settings has the red emergency stop / resume button (`POST /api/autonomy/stop`). |
| Phone tools | `media_control`, `now_playing`, `play_music`, `navigate`, `open_app`, `open_url`, `recent_notifications` (opt-in, never Astra's own notifications, returned marked as untrusted), `phone_status`. Arguments are validated strictly (`ToolValidator`) before anything runs. No calls, SMS, or settings changes. |
| Owner panel | Status, autonomy mode, connected accounts (`/api/integrations`; connecting new accounts is done from the PC app), devices (`/api/devices`), history (`/api/history`), toggles, re-pair / unpair, version. |
| Missing endpoints | 404/501 show "not available on the server yet (VPS update pending)" instead of failing. |

### Android Auto (officially supported categories only)

Implemented per [developer.android.com/training/cars](https://developer.android.com/training/cars):

- **Messaging**: Astra's replies and inbox items are one `MessagingStyle` conversation notification
  with a Reply action (`SEMANTIC_ACTION_REPLY`, single `RemoteInput`, `showsUserInterface=false`,
  mutable explicit `PendingIntent` to a non-exported service) and an invisible Mark-as-read action
  (`SEMANTIC_ACTION_MARK_AS_READ`). The car reads them aloud; a voice reply becomes an assistant
  run with `source:"android_auto", inCar:true`, and her answer is appended to the same conversation.
- **Media**: `AstraMediaService` (Media3 `MediaLibraryService`) makes "Astra" appear in the car's
  media launcher. Voice search ("Hey Google, play *what's on my calendar* on Astra", or in Hebrew)
  sends the query to Astra and plays her spoken reply as the audio item. Browsable "Talk to Astra"
  tab: "Ask Astra for an update" plus her recent replies. Only Android Auto, system UI, Google
  voice and the app's own controllers may connect.
- **Car detection**: `androidx.car.app.connection.CarConnection` (`CONNECTION_TYPE_PROJECTION`)
  sets `context.inCar=true` in heartbeats and runs so Astra keeps answers short and voice-first.
- Declared in `res/xml/automotive_app_desc.xml` with `<uses name="notification"/>` and
  `<uses name="media"/>`. No custom templated car UI, no vehicle properties.

### Testing Android Auto without a car (Desktop Head Unit)

1. On the phone, install Android Auto (built into Android 10+, "Android Auto" in Settings).
2. Enable developer mode: Android Auto settings > tap **Version** 10 times > accept.
3. Overflow menu > **Developer settings** > enable **Unknown sources** (required for sideloaded
   apps, otherwise Astra is hidden in the car launcher).
4. Overflow menu > **Start head unit server**.
5. On the PC, install the DHU: Android Studio SDK Manager > SDK Tools > **Android Auto Desktop
   Head Unit Emulator** (or `sdkmanager "extras;google;auto"`).
6. `adb forward tcp:5277 tcp:5277`, then run `$ANDROID_HOME/extras/google/auto/desktop-head-unit`.
7. Check:
   - Astra appears in the media launcher; open it, browse **Talk to Astra**, play
     "Ask Astra for an update".
   - Voice: press the mic in the DHU (or type `mic begin` in the DHU console; the PC microphone
     is used) and say "play the weather on Astra"; her spoken answer should play.
   - Messaging: send something to the phone's inbox (or reply in the phone's chat with the app in
     the background); the DHU shows a notification, reads it aloud and lets you reply by voice.
   - `phone_status` from WhatsApp should report `inCar: true` while the DHU is connected.

## Build

```sh
./gradlew lint test assembleRelease
```

Release signing is read from the environment (`ASTRA_KEYSTORE_PATH`, `ASTRA_KEYSTORE_PASSWORD`,
`ASTRA_KEY_ALIAS`, `ASTRA_KEY_PASSWORD`); without them `assembleRelease` produces an unsigned APK.
CI decodes the keystore from repository secrets (`ASTRA_KEYSTORE_BASE64` etc.). The keystore is
never committed. versionCode is the GitHub Actions run number.

Unit tests: API client against MockWebServer (pairing errors, auth/revocation, 404/501, long poll,
lease lifecycle, inbox cursor), tool catalog schema, argument validation and executor, and the
Android Auto notification builder (Robolectric).

## Security notes

- HTTPS only (`network_security_config.xml` forbids cleartext, system CAs only); the setup screen
  rejects non-https URLs.
- The token never appears in logs, crash messages or results; error messages carry only status
  codes and the server's short `error` text.
- R8 minification and resource shrinking for release; `Log.d/v` stripped.
- Exported components: the launcher activity, the media service (Android Auto must bind it;
  controllers are allow-listed), the notification listener (protected by
  `BIND_NOTIFICATION_LISTENER_SERVICE`) and the boot receiver (protected by
  `RECEIVE_BOOT_COMPLETED`). Everything else is internal.
