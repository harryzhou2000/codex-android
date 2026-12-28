# 04 · Build order and tests

Deliver a reader first. Demonstrate each slice with synthetic data and a clean install before adding another layer. Everything below is proposed work. [Protocol baseline](protocol.md) records the investigation already done.

## Milestones

| Slice | Deliverable | Exit condition |
| --- | --- | --- |
| 1 · Offline reader | A single Kotlin Android app with a simulated composer and replies, inline Markdown and media for both roles, static HTML viewer, verified storage and usage screen. Start with local fixtures and no SSH dependency. | Pass the reader fixtures, including sent bubbles, reply streaming and offline playback after process death. Record bytes on disk, transfer counts, memory, cold start and release size. |
| 2 · Read-only SSH | Keystore-backed host enrollment, a pinned SSH connection, WebSocket over the daemon proxy, paged list and history, small-file reads and SFTP downloads. | Open the same fixture from a real host, save offline and reconnect without resuming a thread. Prove the signing adapter and transport on a physical device. |
| 3 · Projects and navigation | Project grouping, sort, title and content search, archived view, subagent and side-chat navigation, thread ID, context, current settings and access indicators. | Traverse a multi-level tree and return to the correct parent item. Verify fallbacks on a server without experimental methods. |
| 4 · Large artifacts and live pages | Picker, uploads, optional manifest helper, resumable transfers, verified ranges and a user-triggered loopback relay. | A warm unchanged movie requires zero media payload bytes with the helper. A live report loads its assets through its originating host. All relay isolation tests pass. |
| 5 · Control | Deliberate join, model, effort and permission changes, send with attachments, queue, steer, interrupt, request handling, goal management and uncertain-delivery recovery. | Two clients on a shared daemon and one competing writer produce correct badges and zero duplicate test submissions after reconnect. |
| 6 · Release gate | Device and host matrix, dependency review, profile deletion, key rotation, upgrade and recovery tests. | Every supported combination has a recorded result or an explicit disabled feature with a reason. No credentials, private sessions or media in test artifacts. |

## Android scope and provisional targets

- Begin with one Gradle app module, Kotlin coroutines, a lazy Compose timeline, a small Room index, an app-private file store, system WebView and Media3 with platform codecs. Use interfaces for the SSH stream, RPC transport, blob source, clock and player. Keep pure state and cache tests runnable without an emulator. Add dependencies only after measuring the release build.
- Start evaluation at API 28 and the latest supported Android API on both a constrained emulator and a midrange physical device. Record the device, OS, WebView, app version, fixture size and host CLI version with measurements. Confirm the minimum SDK after SSH and WebView tests.
- Proposed budgets are a shrunk per-device APK under 20 MiB, cached project list visible within 1 second on a cold start, and a warm 1 MiB document readable within 500 ms on the reference device. Report median and p95 over 20 runs. Revisit based on the first measured baseline.
- Start with 30 rows per page, two simultaneous bulk downloads, one visible WebView and one playing media item. Test a 10,000-thread index and a 500 MiB video with a suitable cache allocation. Peak memory must not grow with total media length. Avoid bundled browsers, transcoding, background polling and permanent services.
- Track cache hits, bytes downloaded, verified bytes reused, evictions, peak memory, dropped frames and command latency during a transfer. Keep diagnostics local and content-free. Compare a scrolling session with and without playback or file transfer.

## Reader fixtures

Use a reproducible synthetic directory per host. Store fixture recipes and expected hashes in tests. Avoid committing large movies or captured conversations.

| Fixture | Assertions |
| --- | --- |
| A sent message with emphasis, a table, a code fence, a pasted image, audio and video, followed by a streaming reply | Both messages render inline in order. Play and seek without leaving the timeline. Queued preview becomes one delivered bubble. No repeated download on server echo. Two intentional identical sends remain distinct. |
| UTF-8 Markdown with CJK text, a table, nested lists, code, relative links and an embedded PNG | Streaming and completed versions converge. A linked Markdown document resolves its own relative assets. A PNG also referenced as base64, HTML and an SFTP file yields one verified blob in this profile. |
| Two identical HTML reports with different `./plot.png` files, CSS URLs, anchors and a missing dependency | Correct images per report and visible missing asset. A new image at the same path, size and timestamp changes the refreshed preview. The pinned old report remains intact. |
| JPEG, PNG, animated image, MP3 or AAC, MP4 with H.264/AAC, WebM and an unsupported codec | Zoom, play, seek, pause, rotate, resume position and graceful unsupported-format handling. No autoplay. Seek near the end of a large download and interrupt the transfer. |
| Concurrent requests, partial file, corrupt chunk, changing file, full disk, killed process and low-space eviction | No corrupt publication, duplicate final blob or lost pinned version. A retry uses only compatible verified ranges. Clearing one profile leaves another untouched. |
| Cold restart with networking disabled | A saved thread, document, stylesheet, poster and completed movie reopen with no RPC or network request. Missing and partial items remain labeled. |
| Hostile HTML, oversized data URL, active SVG, circular imports, path traversal, symlink race and Windows junction escape | No script, app bridge, unapproved file, unsolicited network request, auto-forward or unbounded allocation. |

## Integration matrix

Run the same scenarios against **Linux OpenSSH**, **Windows OpenSSH** and **macOS Remote Login**, with a shared app-server daemon and separate disposable Codex homes. Include IPv4 and IPv6 loopback, spaces and Unicode in paths, login banners, missing SFTP, denied forwarding, a stopped daemon and a changed SSH host key. Run once with the optional helper disabled.

1. **Identity.** Generate a non-exportable device key. Test a rejected fingerprint, a valid unlock, lock timeout, re-enrollment, key rotation, import failure and profile deletion. Inspect backups, logs and app storage for sensitive material.
2. **Navigation.** Use duplicate titles and project names, a fork, nested subagents, a saved side chat, an unrelated attached thread, an archived child and a missing temporary child. Change sort and search mid-page. Switch hosts while a search is in flight. No stale result should move the active thread or its draft.
3. **Writer ownership.** List and read from two clients on one daemon. Use a second isolated server process sharing only the disposable test history to produce a writer conflict. Confirm that the active turn on the first daemon is not labeled locked. Stop the competing writer cleanly, retry Join and verify that no file or lock manipulation was needed.
4. **Control.** With a mock model, queue two messages, reorder them on desktop, race a steer against completion and drop SSH after submission but before acknowledgement. Repeat for a goal edit made on both clients. Verify the selected child ID, one delivery, correct budget and visible conflicts. Test disabled goals, queue capacity, rejected approvals and reconnection.
5. **Relay.** Run different pages at the same port on two hosts and a canary page on the phone. Test path, query, fragment, CSS, HTTP range, WebSocket reload, redirect to another port, invalid TLS, credentials in URLs, another app reaching the adapter and SSH loss. Only the approved origin may be reached. Confirm the listener disappears and the phone canary receives zero traffic.
6. **Compatibility.** Exercise default and experimental schemas, unavailable features and silently ignored filters. Capture only sanitized, minimal protocol fixtures. Record failures by OS, client and daemon versions instead of assuming feature parity.
7. **Settings and context.** Copy the full child thread ID and check it against the active target. Change model and effort on desktop, then on Android. Race an active-turn update against completion. Test a disallowed permission profile, a confirmed scope increase and a stale acknowledgement. Compare last usage with cumulative usage across reconnect, compaction, model rerouting and a missing context window.
8. **Uploads.** Send, queue and steer with an image and supported audio. Send a video as an explicitly disclosed file reference. Check another client can access each host file. Test duplicate selection, unsupported models, permission denial, revoked URI access, host switch, interrupted upload, bad digest, a queue held through restart and cancellation. No transfer may retarget another thread or overwrite an existing file.
