# Codex Remote for Android

A lightweight Kotlin and Compose client for your own Codex sessions. Android connects over SSH and runs `codex app-server proxy` on the host. The proxy speaks WebSocket over the SSH channel to the shared daemon. Your Codex login, model provider, tools and running work stay on the host. No extra bridge, bundled browser or public app-server port is required.

**Preview 0.1.9** targets Android 9 and newer. Select **Try the offline reader** before configuring a host. See [verification and compatibility](TESTING.md) for the tested combinations and gaps.

## Connect

1. On the host, sign in to Codex under the SSH user. Start the shared daemon with `codex app-server daemon start`. Check `codex app-server daemon version` for both CLI and running server versions. The tested version is 0.180.0. Existing daemons can outlive CLI upgrades. A daemon update can interrupt work.
2. Ensure the SSH account can run `codex app-server proxy` without a terminal, banners on stdout or shell prompts. Use the same Codex home as the other clients. If the noninteractive shell cannot find `codex`, the default launcher retries `~/.local/bin/codex` on the same SSH connection. You can set **Codex executable on host** to an absolute path without spaces or shell arguments. An explicit path takes precedence. A wrapper on the host can set PATH or CODEX_HOME and must preserve binary stdin/stdout. Enable SFTP for files and SSH TCP forwarding for local URLs.
3. Open **⋮ → Add remote** on the sessions screen. Give the computer a short name if desired. Copy the device public key into the host user's `~/.ssh/authorized_keys` and verify the presented SHA-256 host fingerprint through an independent trusted channel. A changed key is rejected. Only re-enroll after checking it. Keys generated on Android use non-exportable Keystore P-256 signing. Compatible imported keys are encrypted with a Keystore AES key and decrypted in memory when connecting. Passphrases are never saved. Key support depends on Android and JSch.
4. Leave the readable directory empty for automatic access to the current project, session working directory, upload directory and Codex-generated images. Set a narrow absolute directory to restrict automatic SFTP reads. Leave the upload override empty too. The first upload creates `.android-uploads` in the daemon’s reported Codex home, normally `~/.codex/.android-uploads`. The folder must be a real directory. Android checks mode `0700` on Unix. Windows inherits the parent’s access controls. To use another location, enter an existing private absolute directory. The SSH user and Codex must see the same files. Restrict access on the server, especially for shared or writable trees. Client path and realpath checks cannot eliminate filesystem races.

**Save and connect** saves the profile before opening SSH. If the host is unreachable, authentication fails or the Codex proxy cannot open, use **⋮ → Manage remotes** to edit it or retry. The app saves a host fingerprint only after you verify it. A failed new connection does not become the automatic launch target.

**⋮ → Options → SSH device key** and **Add remote** copy the same public key. Each installation uses one Android Keystore signing key across device-key profiles. Imported keys stay separate. On upgrade the app adopts the most recently used saved device key it can find. Previously saved profiles can also authenticate with their original key on the same pinned endpoint. If an older failed setup left no profile, check that the host accepts the shared key. Forgetting a remote keeps the shared key. Clearing app data or uninstalling removes it.

The app uses private local storage and excludes settings and files from backups. Cached history and artifacts are readable inside the app without unlocking the SSH key. Protect the device with a screen lock. **Manage remotes → Forget remote** removes local profile data. Revoke the public key and clean up uploaded files on the host separately.

## Sessions and messages

The home screen groups sessions by project. Select a remote at the top, tap a project name to fold its sessions, use the folder to browse files or the pencil to start a session there. **New session** opens setup with an optional project and working directory. **⋮** contains Add remote, Manage remotes, archived sessions and Options. Manage remotes lets you edit the connection, connect or read offline. The last connected device-key profile reconnects at launch. Imported keys require an explicit unlock. Disconnect or choose offline mode to stop automatic connection.

**Remote order** follows the order you added the computers. Connecting, retrying and renaming keep their positions. Hold a remote at the top or use **⋮ → Manage remotes → Reorder**. Drag a handle or use the arrows. Changes save automatically and new remotes go at the end. **Reset to order added** restores the original order. When upgrading from an older version, the saved list becomes the starting order because those versions did not record when you added each remote.

**Options** contains account information, the per-remote send default, the file cache limit, accent colors, folder access, port forwarding and About. You can reach it from the session list or an open thread.

- Open **⋮ → Options → Remote Codex account** to see the connected daemon's authentication type and, when available, ChatGPT email, plan and workspace. The SSH login is separate. These details are shown only while online and the client never requests an authentication token for this display.
- Search titles or content, sort sessions, switch to archived sessions, or create a new session. Project names take precedence over paths. Open **Related chats** from the thread header. **Subagents** and **Side chats** each show the most recent activity first, with separate counts. Other attachments have their own tab when available. Parent and fork links stay above the tabs. Search results and offline project lists also separate these groups. Thread actions include rename, fork, archive and restore.
- **Running**, **Needs approval**, **Needs input** and **Needs review** show live activity on the session list and in related chats. The app uses daemon events and periodically refreshes visible sessions while the list is open. Offline lists hide live indicators. A private Desktop process may not expose its activity through a separate daemon.
- Opening a thread reads history without resuming. Scroll up to page back. Three or more consecutive actions in one turn collapse into a single line with counts and failure status. Expand the group and individual tool summaries for arguments and output, **View image** for a zoomable image, or edits for diffs and links to current files. **Files** from the thread or its project header opens the most specific matching project directory, falling back to the session directory within the host's readable root. The session list's **⋮ → Files** action still browses the whole approved directory.
- **Queue without joining** works on eligible threads with server queue support. Type a follow-up in the composer and tap **Queue**, even when the composer says **Locked**. Tap **Queue · N** above the chat to see pending messages. “Queued on host” confirms acceptance. An attached owner can pick it up after its turn or while idle. With no owner the input may wait until the thread resumes. Check the queue and history before resending. While a chat is open without joining, the app checks the host for updates every six seconds. A running turn shows **Thinking**, a short activity summary or a waiting status above the composer. A separate owner may expose less detail than a joined session.
- **[Steer without joining](#steer-without-joining)** appears in the send menu when the remote helper and its five hooks pass the trust check. It also works when the composer says **Locked**.
- **Join** resumes a session and may dispatch queued work or an active goal. A running turn alone does not establish a writer conflict. A conflicting writer is shown when reported by the daemon. Retry after that writer releases the session. The client never removes host locks.
- Tap the title for thread ID, context and routing details. Usage can be unknown until the daemon reports it. Use the permission and model controls below the draft to change access, model and effort. Available options depend on server policy. The thread menu includes goals, queue management and session actions.
- Tap **+** for photos, videos, audio, files and send settings. After joining, an idle send starts a turn. During a turn the send button shows the current default for this remote, initially **Queue**. Hold it for a one-time **Queue** or **Steer** choice. Steer targets the expected turn ID and never retries as a fresh turn. Codex 0.180.0 controls preemption through the host's `instant_interrupt` feature. The app reads this setting when available and leaves it unchanged. There is no per-message override. Even with instant interruption disabled, a steer may wake waiting tools. Choose Queue to wait. The square **Stop turn** button asks for confirmation.
- After joining, **Resume** appears for the latest interrupted or failed turn. Confirm the displayed continuation to start a new turn in the same thread. The app checks the latest turn again before sending. The server does not offer an atomic resume of a stopped inference. If another client is active, coordinate before resuming.
- Draft text and selected files are stored privately per host, account and thread. They survive closing the app. Resume leaves drafts intact. Sending clears the submitted draft after acknowledgement. If delivery is uncertain, check history and the queue before retrying.
- Screen off closes SSH and port forwarding. After unlock or an unexpected connection loss the app retries up to four times with increasing delays. It rechecks the pinned host, account and Codex home before rejoining the previously joined chat if it is still open. Rejoining can dispatch pending server work. The app never automatically resends a draft or reopens a forwarded port. Encrypted imported keys may require their passphrase again. After retries, use **Reconnect** on the offline banner. Explicit offline mode and manual disconnect stay offline.

## Steer without joining

1. Install [codex-steer](https://github.com/harryzhou2000/codex-steer#install-on-the-codex-host) on the session host as the SSH user. The helper, hooks and daemon must share the same Codex home and inbox. The tested helper version is 0.2.0.
2. [Review and trust the five commands](https://github.com/harryzhou2000/codex-steer#review-and-trust-the-hooks) in **Desktop → Settings → Hooks** or `/hooks` in Codex CLI. Reopen the target session to load the hooks. Android never grants trust. A successful check verifies configuration, but an already running client may still need to reload it.
3. On Android, connect and open **⋮ → Options → Steer without joining**. The card shows the CLI version, readiness and any affected hooks. Use **Check again** after a change. The app checks each connection, including reconnects, and checks again just before sending.
4. Open an eligible session and type a message. Tap the arrow next to **Queue** or hold the send button and choose **Steer without joining**. During a running turn, the remote’s **During a turn** setting selects the primary action. If the session looks idle, **Queue** stays primary when available. Offline, archived and input-restricted sessions cannot use the helper.

| Action | What happens |
| --- | --- |
| Queue | Adds a follow-up through the daemon. This works independently of codex-steer on hosts that support the queue. |
| Steer without joining | Sends the exact thread ID to codex-steer. A live turn can receive the message through `PostToolUse` or `Stop`. Android never requests urgent delivery or changes `instant_interrupt`. If the thread is idle or finishes before delivery, the helper can queue once and request a resume. |
| Steer after joining | Uses the daemon’s native `turn/steer` with the expected turn ID. |

Check the receipt above the composer. A hook receipt confirms that the hook returned the message. A queue receipt confirms acceptance, and a resume request can still fail. If delivery is uncertain, Android keeps the draft and never retries automatically. Inspect the thread, queue and `codex-steer events` before resending. Attachments sent through the helper are uploaded after confirmation and included as Markdown references to files on the host.

Android runs `doctor --json` and `send --session ID --stdin --json --timeout 60` over separate SSH channels without a terminal. Message text travels on UTF-8 stdin. Discovery starts in the SSH account’s `CODEX_HOME` (default `~/.codex`). Windows uses `bin\codex-steer.exe` or `python -I` with `bin\codex-steer.pyz`. Linux and macOS use `bin/codex-steer` or `codex-steer` on PATH. If your Codex launcher sets a custom home, make it available to the noninteractive SSH login too. The app rejects a home that differs from the daemon’s.

## Questions and approvals

A blocking question or approval received over the current connection opens above the current screen. Check the remote and session title, then review the choices. Use **Next** and **Back** to check several answers before sending. Questions can offer descriptions, a custom answer or a masked input. Nonblocking questions appear in the review banner. **Review later** keeps an unfinished answer in memory while the request is live. Tap **Review** to return or switch between pending requests in the dialog. Closing the dialog sends no decision.

Command requests show the command, working directory, reason and network or permission details when available. File requests show the matching edit when the host supplies it. Review the raw request under **Request details**. The app respects the decisions offered by the daemon and asks again before a session-wide grant, saved rule or stopped turn. Permission requests can grant access for one turn or the session. Supported MCP requests include typed fields, single and multiple choices and HTTPS browser steps. Complete unsupported verification challenges in the originating client.

Another client resolving a request removes the popup. Disconnecting clears the pending responses, including any secret answers. After reconnecting, only requests delivered by the daemon can be answered. A session controlled by a private Desktop server can show a waiting status without delivering a prompt to Android. Use the owning client for that request.

## Sharing with Desktop

For a remote project, use [Desktop's SSH connection](https://learn.chatgpt.com/docs/remote-connections) and point Android at the same SSH user, Codex home and running app-server socket. Check `codex app-server daemon version` in the remote login. Multiple clients can join the same active turn through one server.

A local Desktop chat may belong to a private stdio process. Sharing history alone does not share that live server. See [upstream attachment discussion](https://github.com/openai/codex/issues/25914) and [writer conflicts](https://github.com/openai/codex/issues/56357). When both clients share the same Codex home, try **Queue** or [Steer without joining](#steer-without-joining). The owning client keeps its lock. Direct controls such as **Stop turn** still require a successful join.

## Rendering and storage

Chat renders Markdown with native Compose text and selectable code. It supports heading levels, nested lists and task markers, quotes, rules, strikethrough, links and horizontally scrollable tables. Fenced code supports copying, lightweight syntax coloring for common languages and previews of Markdown and HTML. The transparent composer keeps the model, permission and send controls below the draft. The composer stacks model and effort when space is tight. Shaded headers separate project groups, code blocks, tool output and dialogs. Lists and horizontal strips have a short spring return at the edges when system animations are enabled.

Markdown links such as `[clip](demo.mp4)` stay inline as links. Use explicit embeds such as `![Photo](photo.jpg)`, `![Clip](demo.mp4)` and `![Track](music.wav)` for media widgets. Local paths refer to the SSH host. A user photo or embedded image opens full size when tapped. Consecutive photos share a row when space permits.

Audio and video show compact playback, download and full-screen controls inside each card. The app reads up to 4 MiB of host file data to extract a video frame or duration and caches poster bytes by SHA-256. Playback fetches the complete file and uses device codecs. Some formats or large indexes may require playback before a preview is available. **Download** saves a copy with the Android file picker. Tap the heart to keep a copy offline. Tap the file size and digest to copy the full SHA-256.

For a file outside the automatic directories, verify its path before choosing **Allow folder**. All chats and documents for this SSH profile and Codex account can then read that folder and its subfolders. The choice survives lock, reconnect and app restart. Use **⋮ → Options → Remote files → Readable folders → Revoke** to stop future reads from an extra folder. Revocation preserves cached files. **Manage remotes → Forget remote** removes the profile and its local data. Host filesystem permissions still apply.

Uploads are checked against their SHA-256 digest. Supported image and audio modalities become model inputs. Videos and unsupported media are sent as Markdown references to host files, as shown in the confirmation. Host permissions still apply.

To send linked HTML or Markdown, select the document and its sibling files together. The upload keeps unique, safe filenames in a directory identified by the set of names and content digests. Relative links such as `./photo.jpg` then work online and from cache. The picker does not infer nested directories or automatically collect dependencies. Use the host file browser for existing directory trees. Absolute `file:///` document references resolve against the host's allowed files.

Open a message as a document or select an HTML or Markdown file to use Android System WebView. Static previews use sanitized markup, a private asset origin, disabled JavaScript and blocked network access. Relative references such as `../../frames/one.png` resolve against the document directory. Automatic reads still require an approved host path and a matching canonical SFTP path. Tap a picture or choose **Open video** or **Open audio** to use the native viewer. Closing it returns to the same position in the report.

Reports open while embedded resources load. Repeated references share a download. Ordinary links wait for a tap. The reader accepts 4 MiB of text and up to 2,048 distinct destinations. New automatic resource transfers per report are limited to the smaller of 256 MiB and the cache budget. The reader counts unavailable resources. You can open an individual file to check folder access or load it separately. Complex sites and arbitrary CSS dependencies may be incomplete.

Choose **Copy link** beside **Download** for an opened document, image, audio clip, video or other file. Relative links copy as absolute host paths. A browser or port-forwarding prompt also offers **Copy link**. On an active forward, **Copy URL** offers the original host URL and the temporary phone URL. Synthetic message previews and embedded bytes without a source link have no URL to copy.

The app stores SHA-256 blobs within a host and account scope, with a default **4 GiB** budget per remote account. Change **⋮ → Options → File cache** to 1, 2, 4, 8 or 16 GiB, or enter 64 to 1,048,576 MiB. The setting applies to the active cache and to other caches when opened. Shrinking the limit evicts least recently used files first. Pinned files, open media and draft attachments stay protected and can exceed the new limit. History snapshots and metadata use separate files. Open content online before going offline. Use the heart in the viewer to keep a file or a document with loaded dependencies. Unpinned media may be evicted. Cached paths can become stale. Reload to fetch changed bytes. Transfers are whole-file and require enough temporary space.

For interactive pages, confirm a host-local HTTP(S) URL from a message or **Options → Port forwarding**. SSH forwards the host loopback port to a temporary phone loopback port. Open it in a browser. **Other apps on the phone can reach this port** while active. Avoid forwarding sensitive services. Stop it manually or let it expire after ten minutes, screen off or disconnect. Absolute redirects and TLS names may require the original origin.

## Build

Use JDK 17, Android SDK platform 35 and build tools 35.0.0. On Windows unpack the JDK into `.toolchain/jdk-17` and the SDK into `.toolchain/sdk` under this checkout. The environment script keeps Gradle, Android user data and AVDs there too.

```powershell
. ./tools/env.ps1
./gradlew.bat :app:assemblePreview :app:testDebugUnitTest :app:lintDebug
adb install -r app/build/outputs/apk/preview/app-preview.apk
```

The minified preview uses the local debug signing key for sideloading. Keep that key to install subsequent updates over the same app. The release variant needs production signing. On Unix use `./gradlew` with JAVA_HOME, ANDROID_HOME and GRADLE_USER_HOME set appropriately.

## Design notes

The original [architecture](plans/architecture.md), [rendering](plans/01-rendering-and-cache.md), [SSH](plans/02-ssh-and-relay.md), [sessions](plans/03-sessions-and-control.md), [delivery targets](plans/04-delivery.md) and [protocol investigation](plans/protocol.md) include future work. See [TESTING.md](TESTING.md) for implemented coverage.
