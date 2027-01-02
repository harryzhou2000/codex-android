# Verification and compatibility

Android 15 (API 35) x86_64 emulator, Windows build host, JDK 17 and Codex 0.180.0. The original delivery plan is a wider release checklist.

| Check | Preview coverage |
| --- | --- |
| Build | Debug, instrumentation and minified preview APKs. Preview 0.1.11 is about 4.8 MiB, verified with apksigner and installed on the emulator. Lint has warnings and no errors. |
| JVM | 49 tests including file sorting, old PDF cache entries, local stylesheet references, embedded document links, legacy folder migration, multiple roots, drive discovery, Windows path normalization, message times, summary filtering, the steering command, trust and receipt checks, remote ordering, tool labels, timestamp boundaries, detection of missing commands and older key profiles, gallery deduplication, document media links, URL and drive boundaries, formatted Markdown blocks and rich table cells, syntax coloring and source preservation, related thread grouping and recency, prompt routing and reply schemas, cache resizing, folder scope and persistence, link and widget separation, draft reload and eviction protection, document upload naming, project directory selection, action grouping, account display and cache partitioning, Markdown and action parsing, document safety, digest reuse, pinning, path boundaries, loopback URLs, acknowledgements, project names, usage, writer errors and an opt-in live daemon read. |
| Android UI | 29 test methods, with separate save and restore runs for draft persistence. Device tests cover multiple photos pasted together through Android clipboard actions and the attachment menu, plain-text paste, PDF paging, extensionless PDF detection, malformed PDF recovery, adding and removing folders, draft thumbnail previews, the three-line composer limit, live-only reasoning summaries, assistant timestamps, key migration, a shared identity across profiles and restarts, deleting a profile, editing a failed setup and copying the shared public key. The SVG test checks the pixels Android displays after opening a nested vector image. A gallery tap opens the image from the saved manifest and returns to the original WebView. Clipboard checks cover a report, an image with an escaped filename, video, audio, external web links and both forwarding URLs. Markdown layout, task markers, links opening offline reports, code copying, related-chat tabs and activity states, project folding, the remote list, saved order after a drag, arrow buttons, renaming, retries, removal and reset, the overflow menu, Options, cache settings and About. Questions with multiple pages and free text, deferred review, overlapping requests, external resolution, decision filtering, edit diffs, confirmation of wider grants and validated MCP form values. Compact media layout, side-by-side photos, running and completed turn status, local Markdown send, user image display, image tool expansion and collapse, image viewer, edit details, selection of a persistent running-turn default and one-shot override, offline HTML and Markdown in WebView, synthetic H.264 video and audio sent through the sample composer and played with Media3. |
| Windows | Read-only check on a running managed daemon. Separate disposable app-server and mock model for writes. A second independent Android SSH connection rejoins an active thread and steers the original turn. This tests shared server behavior without the Desktop application. The linked report test follows HTML, Markdown and plain text over SFTP, verifies cache reuse and checks for import cycles in nested stylesheets. The signed preview also checks sort controls, PDF paging, damaged PDF recovery and links inside WebView. The main preview test opens an independently owned session, loads the user's deferred image, loads project photos and a Markdown report with no saved readable directory, opens a report outside the project without a prompt, reloads it after an app restart, navigates a simulated additional Windows drive and returns to Locations, checks a remote video poster and playback, plays an audio file inline, saves it through the system picker, compares the downloaded SHA-256 digest, and checks a queued follow-up and reply after a real Join conflict. It also checks automatic remote selection, Options, account display, the default cache control, a new session and project browsing. |
| Linux | Ubuntu under WSL with a native Linux Codex binary and disposable app-server. Tested with both a Windows-hosted AsyncSSH fixture and a Linux-hosted fixture. The linked report test also runs against the WSL daemon. The Linux-hosted fixture checks creation of the default upload folder and mode `0700` on a POSIX filesystem. |
| SSH integration | Keystore signing, rejection of an incorrect host key, SFTP upload, reuse, fetch, listing, loopback echo and app-server RPC. Both isolated hosts exercise starting a thread, observing the transition from active to idle, queue operations, steer, rename, settings, goals, item paging, fork, archive, restore, resume and the app's joined chat flow. The daemon sends a blocking plan question and a command approval to the Android client. The test returns an answer and verifies the question turn completes, then stops the command turn before execution. |
| Steering without joining | The UI test checks a modified hook, manual recheck, the remote’s send default, long press, an idle fallback warning, an uncertain delivery, draft retention, trust revocation and restricted threads. The optional packaged CLI test exercises a new untrusted installation and a synthetic hook receipt. The SSH harness can use the real helper in a disposable home with a simulated trust response. |
| macOS | Same SSH exec and SFTP design. No macOS host tested. Check the noninteractive PATH and daemon account before use. |

In an additional emulator check on 0.1.11, stopping only the isolated PDF renderer on page two left the main app process running. The viewer offered Download, closed normally and did not keep reopening the document.

The disposable hosts use loopback AsyncSSH, a real Codex executable and a local synthetic Responses endpoint. These tests do not establish compatibility with every OpenSSH deployment, filesystem layout, Android key provider, model, permission policy or codec. The shared daemon is only queried by read-only probes. The writable tests do not use personal sessions.

## Repeat the checks

Use a **disposable emulator without personal data**, with adb on PATH. The UI tests write to the sample workspace. Run from the repository root after setting up the [build environment](README.md#build). Set `CODEX_TEST_EXE` to the native Codex executable for the live read-only JVM check. For a host that already has five trusted hooks, add `CODEX_TEST_STEER_READY=1` to run the actual discovery command and match the Codex home reported by the live daemon. To include the isolated helper test, also set `CODEX_TEST_STEER` to the packaged executable. Use an absolute Codex path without spaces as in the app launcher settings. Gradle may reuse an earlier test result when these variables change. Use `--rerun-tasks` to force a fresh run.

```powershell
. ./tools/env.ps1
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assemblePreview
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
$pkg = "io.github.harryzhou2000.codex"
ffmpeg -v error -y -f lavfi -i testsrc2=size=256x144:rate=15 -t 5 -pix_fmt yuv420p -c:v libx264 .toolchain/video.mp4
ffmpeg -v error -y -f lavfi -i anullsrc=r=16000:cl=mono -t 5 -c:a pcm_s16le .toolchain/audio.wav
foreach ($file in "video.mp4","audio.wav") {
    adb push .toolchain/$file /data/local/tmp/$file
    adb shell "run-as $pkg sh -c 'cat >cache/$file' </data/local/tmp/$file"
}
adb shell am instrument -w -e fixtures 1 -e class "$pkg.ReaderUiTest" "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
```

For the transport checks use Python 3.11+ with asyncssh and supply the emulator serial. The preview check temporarily replaces the installed debug APK with the preview signed by the same key, then restores debug. With no sandbox flag the script expects a running daemon and performs read-only Codex requests. SFTP uses a disposable directory. By default forwarding only reaches a local echo fixture.

```powershell
python -m venv .toolchain/qa
.toolchain/qa/Scripts/python.exe -m pip install asyncssh
.toolchain/qa/Scripts/python.exe tools/transport_smoke.py --serial $env:ANDROID_SERIAL --codex $env:CODEX_TEST_EXE --sandbox
.toolchain/qa/Scripts/python.exe tools/transport_smoke.py --serial $env:ANDROID_SERIAL --codex $env:CODEX_TEST_EXE --sandbox --preview
```

Add `--reports` to the Windows sandbox or WSL run to test nested HTML, Markdown, text, an SVG filename with escaped characters, CSS imports with a cycle, and parent navigation over SFTP. Add `--reports --preview` to a Windows sandbox run to drive the signed preview through file sorting, a two-page PDF, a malformed PDF, a linked SVG, an embedded PDF and links between reports. Use these options separately from `--steer-cli` and `--media`.

To check unjoined steering, add `--steer-cli $env:CODEX_TEST_STEER` to either native sandbox run. Use a standalone EXE or an executable Python archive. The fixture recognizes the generated SSH commands, supplies a simulated `doctor` result for its own home, and passes the received stdin to fixed helper arguments. It never executes arbitrary SSH command strings. Synthetic `UserPromptSubmit` and `PostToolUse` events exercise the real inbox and receipt. The first send blocks native fallback and verifies exact multiline UTF-8, a single hook delivery and an empty daemon queue. The next send follows a synthetic Stop event and runs a real queue and resume request on the private fixture socket. The test checks that the message appears once and the Android chat stays unjoined. The minified preview check uses the hook with a real writer lock, then submits a separate follow-up through Queue. Windows also rechecks after reconnect and unlock. Without the flag the fixture reports a missing helper. The separate UI test simulates queue fallback and receipt failure. No trust records are written.

The Windows preview harness uses the generated `.toolchain/video.mp4` sample and a second stdio server for the session owner. Set $env:CODEX_TEST_OWNER to the Desktop bundled Codex executable to exercise different versions. Otherwise it uses the same binary in two processes. The 0.1.11 report check paired the Windows 0.180.0 daemon with the 0.180.0-alpha.5.1 Desktop binary in an isolated Codex home. The Android 15 emulator's system file picker should default to Downloads in English.

For WSL use `--wsl` with the Linux executable as `--codex` in place of the Windows sandbox options. The harness expects an Ubuntu distribution with Python 3.11+. To test Linux upload permissions, run the script inside Linux with `--sandbox`, a native Codex executable, asyncssh and access to the emulator through adb. Use a POSIX temporary filesystem.

## Lifecycle and attachment tests

Run the following stages separately against the same installed debug APK and test APK. Use the package variable from the UI test instructions. This exercises an interrupted app lifecycle with a saved attachment.

```powershell
foreach ($stage in "save", "restore") {
    adb shell am instrument -w -e draftPhase $stage -e class "$pkg.ReaderUiTest#draftRestart" "$pkg.test/androidx.test.runner.AndroidJUnitRunner"
    adb shell am force-stop $pkg
}
```

Add `--missing-path` to a transport run to simulate a noninteractive shell that reports command-not-found and accepts only `~/.local/bin/codex app-server proxy`. Sandbox runs also verify that a new remote survives both initial host verification and a failed proxy, retaining only the explicitly accepted pin.

The Windows sandbox test closes a live proxy, exercises screen-off and unlock handlers and resumes a manually interrupted turn while retaining a separate unsent draft. The minified APK test checks a marker file in the session folder.

Optional extended checks read eight test files in the debug app's cache. Use two JPEGs named coast.jpg and landscape.jpg, small H.264 clips demo.mp4 and color.mp4, music.mp3, notes.txt and two documents named report.html and readme.md. Reference both photos from each document using sibling paths. Stage them with the same adb push and run-as steps as the playback fixtures. Use only disposable test assets.

- Add `-e media 1` to the reader instrumentation run to exercise both linked documents and the additional playback samples.
- Add `--media` to the Windows `--sandbox` transport command for automatic upload directory creation, single-tap attachment upload and digest readback through a real isolated daemon and synthetic model. This also opens a generated report with 98 image placements, checks all 91 distinct images over SFTP, verifies more than 24 MiB of resources and blocks a file outside the approved root. The fixture advertises image support. Optionally supply `--local-page PORT` to send a localhost link and check for HTTP 200 at the root of an explicitly selected local service through an SSH forward. The response body is not saved.

## Visual checks

On a disposable emulator, add `-e screenshots 1` to the Android UI command to capture sample screens in the app cache. Use `adb shell cmd uimode night yes` and `adb shell cmd uimode night no` for dark and light themes. Check the session list, remote order dialog, tools, questions, related chats, Markdown and Options. Repeat the conversation test on a narrow display with enlarged text. Check that both model and effort fit and the locked composer still shows Retry join and Queue.

The UI uses [Material 3 tonal elevation](https://developer.android.com/develop/ui/compose/designsystems/material3) for surfaces and [Compose touch target guidance](https://developer.android.com/develop/ui/compose/accessibility/api-defaults) for controls. The [overscroll effect](https://developer.android.com/reference/kotlin/androidx/compose/foundation/OverscrollEffect) applies resistance to unused scroll distance, then uses [spring motion](https://developer.android.com/develop/ui/compose/animation/quick-guide) to settle. Tests check edge displacement and return, reversal, normal scroll consumption and programmatic input.

## Remaining validation

Physical devices, API 28, macOS, imported key variants, private Desktop UI prompts, end-to-end media attachments with live model providers, long-running background recovery, large-history memory use and the full [performance matrix](plans/04-delivery.md) remain unverified. The tests exercise both local binaries with a synthetic model. They do not authenticate with a live MCP service. Experimental RPCs may change. Unsupported operations can be unavailable or return a server error. A pre-existing Desktop turn picking up a live hook message remains unverified. The optional helper runs on the SSH host. File storage uses a private index and snapshots. Byte-range downloads, a biometric gate and background sync remain out of scope.
