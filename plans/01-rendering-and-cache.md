# 01 · Documents, media and storage

**Priority one.** A report should look right, open quickly the second time and still work when the host disappears. The reader, full-screen viewer and player all share one verified store. No viewer gets an SSH client.

## Messages render in place

Both sides of every conversation use the same block renderer, including subagents and side chats. Pressing **Send** or **Steer** immediately shows formatted Markdown and embedded local attachments with a pending indicator. **Queue** shows the same preview in the queue until dispatch. A tap on a document can expand it, but reading a message or playing an attachment requires no separate viewer.

- Preserve the original text for copy, edit and retransmission. Render paragraphs, emphasis, links, fenced code, tables, quotes and lists in order. A literal path inside a code fence stays code. Embed Markdown images where they occur. For attached or approved audio and video, show an inline audio player or a playable video poster with duration and seek controls. Keep a stable aspect ratio while loading. Never autoplay.
- Use typed message parts and recognized Markdown media links to build one ordered list of blocks. Associate each uploaded attachment with its logical slot. Collapse a duplicate link and attachment for that slot while preserving intentionally repeated media in separate paragraphs. Resolve links to approved cached objects first. Show a tap-to-load card for untrusted paths or external sources. An arbitrary URL in generated text cannot initiate a download.
- Use a stable local message key through upload, queue, dispatch and server confirmation. Match the outgoing `clientUserMessageId` to the queued submission or returned user message `clientId`, then bind the canonical thread, turn and item IDs. Keep the original when acknowledgement is uncertain. Do not coalesce two deliberate sends just because the text or file digest matches.
- Render incoming deltas progressively. A partial Markdown link or code fence must not cause speculative fetches. Reconcile the completed item without losing scroll position or restarting playback. Reopening history, including output authored from desktop, uses the same renderer and content store.

## Upload from Android

1. Pick images and videos with the [Android photo picker](https://developer.android.com/training/data-storage/shared/photopicker) and audio or files through the system document picker. Accept share intents into a draft with explicit destination selection. Read only granted content URIs. Show thumbnail, size, type, host, thread and remove/cancel controls before transfer. Never send an Android URI to the daemon.
2. Stage immutable bytes privately and compute the digest while streaming. Check type, byte limits and available space. Preserve originals unless the user chooses a transformation such as removing location metadata. Give each transformed file its own digest. Pin pending bytes until delivery is resolved.
3. On user action upload through SFTP to a configured, user-approved directory readable by this thread's environment, or use a separately enabled helper upload capability. Prefer a private directory outside repositories. Never expand sandbox permissions to make a file readable. Use generated names, exclusive temporary creation, restrictive per-user access and atomic rename after length and digest verification. Verify via host hashing or read-back when necessary. Avoid overwrites and shell commands. Reuse only a verified remote object within the same authorized scope.
4. Show progress, pause/cancel, retry and a distinct **Uploaded** state. Separate file transfer success from message delivery. If a transfer fails, retain the draft and keep the incomplete message unsent. Only resume verified compatible partials. Bind the host reference to the existing local blob so the sent bubble needs no download.
5. Confirm model capabilities and final thread identity before submitting. Use the same attachment representation for supported start, steer and queue inputs. If the active turn changes during upload, retain the draft and require a new steer decision. A queued item may execute much later. Keep host files available through dispatch, reconnect and uncertain delivery. Explain retention and provide deliberate cleanup for unreferenced uploads. Never remove the user's source file.

| Media | What the session shows | What the daemon receives on the baseline |
| --- | --- | --- |
| Image | Inline image with zoom and original dimensions | `localImage` with a host path for a model accepting images, or a supported bounded inline representation. |
| Audio | Inline player with duration and seek | `localAudio` with a host path when the model and server accept audio. |
| Video or another file | Inline player for playable video, otherwise a file card | A readable host file and an explicit Markdown link in the text, only with the user's agreement. The current protocol has no native video input. |

If a model cannot consume the selected media, explain the limitation before sending. Offer a supported model or a file reference. Never claim a model saw the contents just because the phone rendered them. The host path must work for the selected environment, including Windows and remote workspaces. A link sent to another client should still be useful without the phone's local database.

## From a turn to a preview

1. Render streaming agent text as incremental Markdown. Keep the unfinished block cheap to replace. On completion, reconcile against the authoritative item and cache its final UTF-8 source. Retain code fences, copy, tables, lists, links, quotes, language hints and horizontal scrolling for wide code. Treat raw HTML in chat as inert text or a separate preview.
2. Extract typed references from Markdown links, image nodes, file-change cards, `imageView`, generated images, structured tool results and user image/audio inputs. Detect an HTML fence or linked HTML/Markdown document and offer **Preview** and **Source**. Show the origin and availability before fetching. A URL mentioned in prose never triggers a network connection.
3. Resolve each reference against the owning item's host, thread, working directory and document directory. A linked document sets a new base for its dependencies. Keep Windows drive paths, escaped spaces, Unicode, fragments and POSIX paths distinct. An opaque `fileId`, unavailable sandbox URI or unsupported tool attachment gets an honest placeholder. Never invent a filesystem path for it.
4. Materialize authorized sources through the table below. Validate type from bytes and context, cap individual sizes and total expansion, then build a bounded manifest of allowed dependencies. The UI can show text first while images arrive. No nested fetch may expand the original access grant.

| Source | Fetch policy |
| --- | --- |
| Final text, embedded bytes, data URLs and base64 output | Stream-decode with quotas. Hash decoded bytes, ignoring base64 whitespace and transport wrappers. Use the original file bytes before text decoding. |
| Host file opened by the user | Prefer the [optional helper](02-ssh-and-relay.md#file-access) for immutable versions, otherwise stream over SFTP. Reserve `fs/readFile` for small, explicitly authorized files because it returns one base64 value. |
| Relative stylesheet, image, poster, audio or video | Resolve only within the approved document tree. Parse HTML attributes, `srcset` and CSS URLs with real parsers. Bound depth, count, bytes and cycles. Show a missing-asset card on failure. |
| Host-local web service | Offer [Open via SSH](02-ssh-and-relay.md#host-local-urls). Live pages, cookies and API replies stay outside the offline document store. |
| Other web URLs | Ask before opening externally. Never forward host credentials, automatically import trackers or fetch arbitrary links from generated content. |

## One store, two kinds of identity

Within a **profile** (pinned SSH host identity, SSH user, daemon home and account scope), one blob is identified by `SHA-256(original bytes)`. Files at different paths, duplicate tool outputs and copies in different threads share it. Timestamps, paths, MIME declarations and URLs are lookup hints. Replacing a host key or switching accounts opens a separate namespace. No cross-profile existence probes.

| Record | Fields and purpose |
| --- | --- |
| Source revision | Profile, thread, turn, item, reference slot, locator, base directory, remote version hint, last verification, digest. Keep previous bindings for saved snapshots. |
| Blob | Profile, digest, byte length, verified type, access time, pin count, open handles. Store bytes in app-private files, never in the metadata database. |
| Document snapshot | Root digest, base context, mapping of normalized dependency names to verified digests or missing entries, renderer and sanitizer versions. |
| Derived object | Key by source digest, transformation, dimensions and implementation version. Rendered pages also depend on the complete document snapshot, theme and font scale. Evict derivatives first. |

**Example.** Two projects have byte-identical `index.html` files referring to `./plot.png`. Their HTML uses one blob. Their manifests map the image to different digests. Replacing only one PNG changes only that preview. Reopening a pinned version still shows the old PNG.

## Transfer and invalidation

- Look up a verified digest before opening a transfer. Coalesce simultaneous requests by known digest, otherwise by scoped locator and version until the digest is available. Concurrent writers of the same final blob converge on one atomic publish.
- A helper may hash a stable file on the host and return its digest and length. A local hit then costs a small metadata exchange. With plain SFTP, identical size and modification time cannot prove equality. Label cached content with its verification time, offer **Refresh** and re-read to guarantee freshness. Recheck dependencies even if the parent digest is unchanged. A new path can require a first download before deduplication.
- Stream to a private temporary file on the same volume. Check limits while reading, hash incrementally, compare expected length and digest when supplied, then atomically promote and commit the index. Reject changed versions, truncated bytes and mismatched digests. Never replace a working snapshot on failure. Recover orphan files and dangling rows after process death.
- For interruption, persist partial ranges only with a stable version. Resume against that version, invalidate on mismatch and verify the final whole-file digest. Without a stable version restart. Cancel work after the last consumer leaves unless **Save offline** is active.
- Initial playback uses a verified local file and supports seeking offline. For large movies, add a Media3 data source that requests only needed ranges against a fixed manifest. Verify each chunk against its manifest before exposing it. Publish the complete blob only after a full byte-order hash. Without chunk hashes show download progress or a clearly separate streaming state. Never mark a partial movie available offline.
- Start with a configurable 512 MiB soft limit and a free-space reserve. Estimate space before downloads, count partials and derivatives, evict least recently used unpinned, unopened blobs and expose per-host usage. Offline saves pin the entire selected dependency set. If it cannot fit, offer a partial save with an explicit missing list or cancel. Removing a pin must preserve other snapshots' references. Handle cache loss gracefully.
- Use private, backup-excluded persistent storage for offline saves. Keep credentials out of the store. Remove references, files, previews and WebView data on profile deletion. Mask sensitive content when the profile is locked. Do not log document bodies, filenames, URLs with tokens or digests.

## Viewer boundaries

**Markdown and HTML.** Use a native Markdown renderer for long chat lists. Open full documents in one on-demand WebView with an app-owned HTTPS origin and per-document opaque paths. Serve only exact manifest entries through an asset loader. Intercept unknown requests with a denial, never a network fallback. Allow anchors and approved internal links. Parse and sanitize markup and CSS, remove scripts, event handlers, forms, frames, refresh, service workers, base-tag overrides and active SVG. Apply a restrictive content security policy. Disable JavaScript, file/content access, network loads, cookies, bridges, downloads, popups and mixed content. Provide source view if rendering fails. Re-sanitize stored sources after policy changes.

**Interactive content.** A static snapshot may omit a chart script or live application. Make that visible. A live localhost page uses the separate, explicitly authorized relay viewer. It never inherits offline document access. Keep arbitrary downloaded scripts disabled in the first release.

**Images, audio and video.** Offer pinch zoom, fit, dimensions and alt text. Subsample large images and bound animated frames and decoded pixel counts. Use a single Media3 player with platform decoders, play/pause, seek, speed, fullscreen and resume position. Use poster placeholders in the timeline. Release on dismissal, respect audio focus and disable autoplay. Unsupported codecs keep the original bytes and show the reason. Offer an explicit, temporary read-only share grant for one selected object.

## Exit test

Run the [reader fixtures](04-delivery.md#reader-fixtures) with network counters and a cold process restart. The same verified content must serve chat, document and player, including relative resources in airplane mode. Count actual bytes on disk and bytes transferred separately.
