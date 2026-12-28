# 02 · SSH, keys and local URLs

## Connection contract

The user selects a host profile. Use one foreground SSH connection with independent channels for control, file transfers and explicitly opened services. Prioritize control messages over bulk reads and bound the number of transfers. Keep Android background work off by default.

1. Authenticate to the operator's SSH endpoint. Verify the host key **before** presenting any client signature. Open an exec channel without a PTY and use a fixed `codex app-server proxy` command. Separate stderr from the byte stream and cap diagnostic output. Never combine model text, a URL or a file path with a shell command.
2. Perform an RFC 6455 WebSocket upgrade on `/` over the channel's input/output streams. Use plain text messages inside SSH with client masking and no optional compression initially. Handle fragmentation, ping/pong, close, bounded frames and cancellation. There is no need for a phone TCP listener for this connection. A stream-capable WebSocket library must pass the duplex transport test before selection.
3. Send `initialize`, inspect the platform and server identity, then send `initialized`. Negotiate the experimental API for the [features that require it](protocol.md#method-coverage). Register only request types the app can handle. Never approve host actions automatically. Keep requests, responses, notifications and server-initiated requests distinct, including if their IDs overlap.
4. Give every connection a generation ID. On network loss discard stale events, close previews and channels, preserve drafts and enter offline mode. Reconnect with bounded backoff while visible. Reverify identity, rebuild subscriptions, refresh open thread, queue and goal state, and reconcile uncertain writes. Never replay a start, steer or other mutation blindly.

The host must already have an SSH server, its own signed-in Codex environment and a reachable shared daemon. If missing, show a setup diagnostic such as checking `codex app-server daemon version` in that SSH account. Do not enable cloud remote control, change host configuration, install services, restart a daemon or silently launch a separate stdio session.

| Host | Verify in a non-interactive SSH login |
| --- | --- |
| Linux | Same Unix user and Codex home as the desired daemon, private control socket permissions, PATH and SFTP subsystem. |
| macOS | Check non-login PATH, Homebrew locations on both CPU families and the user context of the managed daemon. Preserve case and Unicode path identity. |
| Windows | Test Windows OpenSSH with the actual default shell and a binary-safe executable or trusted wrapper. Avoid PowerShell text pipelines, profile banners and PTYs. Check user profile, drive mapping, protected socket directory and SFTP path conversion. Keep WSL a separate profile. |

Allow a manually configured, locally trusted launcher per host when PATH differs. A restricted SSH account may expose an operator-installed fixed command. Verify which of SFTP, helper and local forwarding it actually permits. The app-server RPC surface itself is privileged. A mobile UI filter cannot turn unrestricted SSH or proxy access into a read-only account.

## Key and host management

- Generate a per-host signing key in Android Keystore by default. Start with ECDSA P-256 and a library adapter that signs the SSH authentication challenge without exporting the private key. Verify real OpenSSH interoperability, hardware backing where present and authentication prompts on physical devices. Offer the public key and fingerprint for installation by the user.
- Compare Android-compatible SSH libraries with a real signing callback, strict host verification, exec, SFTP, `direct-tcpip`, maintained algorithms, license and measured release size. Reject any integration requiring export of the generated private key. Use the platform and library implementations for cryptography.
- For existing OpenSSH keys, support encrypted imports through the system file picker only after testing the key format. Keep imported material encrypted under a separate Keystore wrapping key in no-backup storage. Require biometric or device credential unlock, minimize decrypted lifetime and never retain a passphrase. Explain that imported keys lack the non-exportability guarantee of generated keys. Never copy a private key to the clipboard.
- Enroll a host by comparing its SHA-256 fingerprint with a trusted independent source, or import a known-host entry. Pin by endpoint and port. Stop on mismatch with old and new fingerprints and require explicit re-enrollment. Keep a separate lock for the app. Disconnect on expiry, device lock or host removal. Disable agent forwarding.
- Support rotation by adding a new public key, testing it and retiring the old alias. Deleting a phone key does not revoke a key installed on a server. Include host-side revocation guidance. Exclude keys, profile metadata, transcripts and blobs from backup and diagnostics. Never import Codex auth files.

## File access

Use the [same content store](01-rendering-and-cache.md) regardless of transport. A file reference is untrusted input. The initial file or directory grant comes from a user action. Resolve paths on the host with OS-aware semantics. Reject ambiguous encodings, traversal, device names, unexpected UNC shares, alternate data streams and symlink or junction escapes. Recheck the opened object and its authorized root. Use a restricted SFTP root or serve only explicitly selected files if the transport cannot enforce containment. Disable automatic dependency traversal in that case.

| Route | Use and trade-off |
| --- | --- |
| SFTP subsystem | Default direct connection for streamed files and offsets. Use typed paths. No host installation. Revalidate on refresh and expect first-download deduplication. |
| `fs/getMetadata` then `fs/readFile` | Fallback for one confirmed small file, proposed 1 MiB maximum. Check size and bound response parsing as the file can change. No range or digest promise. |
| Optional helper on an extra exec channel | A user-installed, versioned, unprivileged command that handles manifests, strong version checks and bounded ranges. Keep it independent of the control channel. No extra network port. |

Proposed helper contract over SSH uses length-delimited requests and bounded binary replies. `hello` advertises version, limits and capabilities. `describe(rootId, relativePath)` opens only an allowed regular file, hashes a stable snapshot and returns an opaque expiring handle, length, type hint, SHA-256 and optional chunk digests. `read(handle, offset, length)` is tied to that version or reports a change. `close` releases it. Bind handles to the SSH session, reject arbitrary commands and arbitrary absolute paths, enforce quotas and timeouts, and release on disconnect. No daemon patch is required. A helper is valuable when hashing on the host avoids retransmitting large movies.

## Host-local URLs

**Example.** A session on the Linux host returns `http://localhost:5173/report?id=7#chart`. Show **Open via SSH** with the host profile, remote port and destination. A tap authorizes this origin for this preview. The service remains on the host. A separate preview for the same port on Windows must go to Windows.

Accept a tapped link from any chat or a URL pasted into **Forward port** on the host screen. Show both endpoints and the remaining lifetime in an active forwards list. Default to the isolated in-app preview. A separate user-requested **Forward for other apps** action can provide a temporary raw SSH local forward and a copyable phone URL, for example `http://127.0.0.1:43821/report?id=7#chart`. That mode needs an explicit warning that other apps on the phone can access the forwarded service. Bind exclusively to loopback, expire promptly, preserve the original URL components and warn if the service depends on the original origin or TLS hostname. Never expose this mode automatically to a generated document.

- Recognize only explicitly parsed HTTP(S) URLs with exact `localhost`, `127.0.0.1` or `[::1]` and a valid port, including the scheme default. Treat `0.0.0.0` as an ambiguous bind address and offer an explicit loopback replacement. Reject userinfo, encoded host tricks, non-canonical numeric forms, LAN addresses, wildcards and arbitrary names. Never follow links or probe ports just because content rendered.
- Use SSH **local** forwarding via `direct-tcpip` to a fixed numeric loopback address and approved port on the selected SSH server. Never resolve user-supplied DNS names on the phone. Retry IPv6 loopback for literal localhost only when appropriate. No reverse forwarding, unrestricted SOCKS listener or LAN bind.
- Start with an in-app HTTP viewer. Bind its local adapter exclusively to `127.0.0.1` on an OS-assigned port. Gate browser access with a one-use random bootstrap capability exchanged for a short-lived, scoped session. Validate the local Host and origin, strip adapter credentials upstream, forward path and query, preserve the fragment in the viewer and restore the approved upstream Host. Handle same-origin redirects, ranges, streaming responses and WebSocket upgrades. Avoid rewriting arbitrary script bodies. Test other local apps attempting access. A random port alone provides no authentication.
- For HTTPS and apps relying on absolute loopback URLs, test an isolated WebView network process with an authenticated, origin-restricted proxy override. Preserve the original hostname, TLS validation, SNI, WebSocket origin and path with CONNECT where appropriate. Disable implicit localhost bypass and direct fallback. A page must never reach phone-local services or a different port. If isolation, authentication or certificate validation cannot be enforced, show an unsupported state. Never downgrade HTTPS or ignore a certificate error.
- Keep the live viewer separate from the static renderer, with disposable browser state, no app bridge or file/content access and explicit consent for scripts. Require a fresh user action for a new origin, including redirects. Enforce restrictions at the adapter and browser network layer, including subresources and WebSockets. Disable service workers, downloads and external intents unless separately supported.
- Show a persistent **Connected to host · port** indicator and **Stop**. Reuse only within the authorized preview. Close listener, sockets, credentials and browser state on stop, host switch, profile lock, background timeout or SSH loss. Never reopen silently. A denied forwarding channel affects only that preview.

The first relay spike must prove isolation, same-origin assets, redirects and cleanup on a device before enabling active pages. If the SSH server disallows forwarding, explain the restriction and leave session browsing available.
