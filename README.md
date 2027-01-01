# WalterYT

WalterYT is an Android app for listening to YouTube videos as podcasts. The current preview supports installation and in-app updates on Android 9 (API 28) or later. Audio playback and YouTube integration are still in development.

## Install and update

Download [WalterYT.apk from the latest release](https://github.com/polonair/walteryt/releases/latest/download/WalterYT.apk) and open it on your Android device.

The app currently uses a Russian interface. To update it without losing your data:

1. Tap **Check for updates**.
2. If a newer version is available, tap **Download update**, then **Install update**.
3. If Android asks for permission, allow WalterYT to install apps from this source, return to WalterYT, and tap **Install update** again.
4. Confirm the update in the Android installer.

WalterYT verifies the APK size, SHA-256 checksum, package ID, version, and signing certificate before opening the installer.

## Builds and tests

All builds and tests run exclusively in GitHub Actions. The **Android** workflow starts from a clean checkout on pushes and pull requests. It uses JDK 17, Gradle 8.11.1, Android Gradle Plugin 8.9.2, Kotlin 2.1.20, and Android SDK 35 for both compilation and targeting.

The `checks` artifact contains unit test results and a debug APK. Debug builds use a simulated update source. For regular use, install the signed APK from GitHub Releases.

## Releases

Keep the package ID `top.polonair.walteryt` and signing key unchanged across releases. Increase `versionCode` and set `versionName` in `app/build.gradle`. For version `X.Y.Z`, push the matching tag `vX.Y.Z`.

During player development, pushes to main and preview tags run focused player and download unit tests. Preview tags also build and inspect the release APK before signing. Pull requests, manual runs and stable release tags run the full suite including the emulator. Only the tag-triggered `publish` job receives the `release` environment secrets, `SIGNING_STORE` (Base64-encoded keystore) and `SIGNING_PASSWORD`. It verifies the signing certificate, generates `update.json` from the signed APK, and checks both uploaded files before publishing the draft release.

The **Published APK** workflow supports two checks for the initial releases:

- `first` installs version 0.1.0 on a clean emulator and checks that the first-launch timestamp survives a restart.
- `upgrade` updates version 0.1.0 to 0.1.1 through the app and Android installer, then checks that the timestamp is unchanged.

See the `public` job log for the results.

## Offline playback preview

The debug APK from the **Android** workflow includes a synthetic queue and a 90-second test tone generated in Actions. Open the queue below the update controls and tap Play. Tap the current title to open player controls. The speed button beside Play opens presets and a slider from 0.5× to 3.0× in 0.1× steps. Changes apply immediately and persist across episodes, accounts and restarts. Playback runs in a Media3 service and continues when the screen is off. Long-press either seek button to change its interval. The player also offers playback speed, a sleep timer and two headset modes. Production builds omit both the synthetic catalog and the signal.

By default the shortest upcoming episodes appear first. Tap the sort control to cycle through the four orders. Long-press an upcoming item to move it to history without resetting its position.

To repeat the checks, run **Android** from GitHub Actions on the desired branch. The emulator enables airplane mode, pauses playback, restarts the process and checks that playback advances from the saved position. The release inspection checks the APK for debug data and prints the dependency tree.

### What the preview checks

The debug queue contains four entries that share the generated signal. Only the Actions emulator enables a fifth entry backed by the runner’s loopback server. Storage settings let you configure the forward buffer and history retention separately, from 1 to 24 hours each. Long-press an upcoming item to move it to history. The queue remembers its sort order and the player remembers playback speed.

The emulator checks an upgrade from the original bootstrap, playback with the screen off, and an in-app update between player builds. The CI transfer fixture streams a WAV file while the same download writes it to disk. No Google account, OAuth credentials or production media source are included. Playback history and positions remain local. The public YouTube Data API does not expose a supported two-way watch history and resume-position interface.

## YouTube preview

The signed preview requires Google Play services and an account listed as a test user in the Google Auth Platform project while consent is in testing. Select **Войти в YouTube**, choose the account and approve read-only access. The first background sync starts after consent. Check the subscription count on the home screen and open **Открыть очередь**. Tap a publication to request playback. Long-press an upcoming item to open it in YouTube. Only download material you have permission to store.

Guest playback opens the public watch page first. It uses a playable direct audio format from the page when possible. Otherwise the player request starts with the visionOS profile and shares a temporary visitor ID and guest cookies scoped to this lookup. The app discards this context after resolution. To switch from a rejected account grant to guest playback, disable **Вход в плеер** while staying signed in for subscriptions.

A playable response without a usable direct format allows one alternative profile after at least five seconds. Login requirements, access denials and rate limits stop selection. A verified guest download promotes its profile for this process. The most recent direct URL stays in memory for up to five minutes, scoped to the account and video. Guest requests use no OAuth or account cookies. To try account-based playback, enable **Вход в плеер** on the home screen and confirm. This optional mode asks Google Play services for the selected account's existing read-only grant. It sends a bearer token only to the fixed HTTPS player endpoint on www.youtube.com with redirects disabled. It never forwards credentials to audio servers or other profiles. The internal player may reject an Android read-only grant. A refusal does not trigger an anonymous retry. Signing out clears the option. Audio transfers start with bounded 512 KiB requests and adjust between 64 KiB and 4 MiB as throughput changes. Audio GET requests follow up to five HTTPS redirects within googlevideo.com subdomains, preserve the requested range and reuse the validated endpoint for subsequent chunks. It accepts direct HTTPS audio URLs with known lengths and no DRM. It chooses the lowest bitrate marked original and treats an entirely unlabelled set of audio formats as one source language. That assumption cannot verify the original language. A sign-in requirement, missing direct URL or unsupported player response can prevent playback. No signature transformation is implemented.

Playback and each subscription sync check the audio reserve, including when a catalog request fails. With the player closed, WorkManager runs one-time refill jobs using the same download logic. There is no separate periodic audio schedule. Android may defer these jobs. The default is Wi-Fi only. The reserve counts the remaining time of a downloaded current episode and the full durations of all downloaded upcoming episodes, regardless of sorting. A new short video does not trigger a download when the reserve is already full. The next automatic download normally becomes eligible 10 minutes after the previous attempt finishes, whether it succeeds or fails. Downloads remain sequential and stop when the configured audio window is full. Failed episodes wait 30 minutes. Manual selection can skip the normal schedule but respects refusal deadlines and a five-second minimum between starts. A login or verification refusal defers only that episode for 30 minutes. Choose 5, 10, 15, 30 or 60 minutes under **Хранение и сеть → Интервал автозагрузки**. Changes recalculate the wait from the last completed attempt. Deferred episodes retain their queue position and do not consume the available audio budget. HTTP 429 pauses all audio requests for at least an hour. Server Retry-After deadlines take precedence. Deadlines survive restarts. Catalog quota limits are tracked separately. A player login refusal does not invalidate the read-only Google authorization. Long-press the episode to open it in YouTube. The app checks file length and media duration before marking it ready. Resume requires matching video, format, track, revision and byte count.

The Android OAuth client is identified by the package name and signing certificate. No client secret, API key or user token belongs in the repository. Google Play services supplies short-lived access tokens. The app keeps the selected account name and channel ID in private app storage. Signing out stops sync and hides local channel data. It does not revoke the Google grant or erase the local catalog.

The default sync period is one hour. WorkManager may defer work. Opening the app does not fetch the catalog. Each sync looks up the current channel, paginates subscriptions, batches channels and video details, and scans upload playlists until an entire page predates the cutoff. This optimization may miss out-of-order publications. Very large subscriptions can exhaust API quota. Private or missing entries are not treated as proof of deletion.

For a signed test build, push a version tag with the `-preview.` suffix and a sequence number. The workflow retains the signed APK for seven days without creating a release. This preview uses the installed stable version code so the next higher stable code can update it.

Signed player HTTP 403 responses appear on the home screen as a fixed diagnostic category. Explicit token, scope, client or project restrictions pause automatic audio attempts while leaving subscription sync available. A manual selection can retry after the applicable deadline. Successful format resolution clears the diagnostic. Generic refusals do not establish that the account needs broader OAuth permissions. The app does not persist raw response bodies or authentication headers.
