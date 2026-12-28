# Codex for Android over SSH

Planning repository for a small Android client that connects to an existing Codex app-server daemon on Linux, Windows or macOS. Each host keeps its own account, tools, files and running work. The phone needs SSH access. It never needs a copy of the host's Codex credentials.

**First milestone** — open a conversation containing Markdown, an HTML report, images, audio and a video. Follow local dependencies, play and seek, then reopen the same material in airplane mode. Identical bytes referenced by a side chat should occupy one cache entry within that host profile. Changing a file in place must produce a new version.

## Plans

| Plan | Decisions and acceptance criteria |
| --- | --- |
| [01 · Documents, media and storage](plans/01-rendering-and-cache.md) | Resolve references, verify bytes, render HTML and Markdown, play media and manage offline storage. |
| [02 · SSH, keys and local URLs](plans/02-ssh-and-relay.md) | Connect to the shared daemon, protect credentials, fetch files and open a host's localhost service through SSH. |
| [03 · Sessions and controls](plans/03-sessions-and-control.md) | Find threads by project, navigate subagents and side chats, identify writer conflicts, queue or steer messages and manage goals. |
| [04 · Build order and tests](plans/04-delivery.md) | Implement small end-to-end slices, measure Android costs and test all three host platforms. |
| [Protocol baseline](plans/protocol.md) | Versioned upstream evidence, local probe results and compatibility checks. |

## Proposed architecture

```text
Android   project list -> thread reader -> document viewer / player
                 |              |                      |
            metadata DB   session controls       verified blob store
                 |              |                      |
                 +------ one authenticated SSH connection per host ------+
                                |                      |                |
Host                 exec: codex app-server proxy    SFTP or helper    direct-tcpip
                                |                      |                |
                     WebSocket to control socket     files       approved loopback port
                                |
                     existing app-server daemon
```

Start with one Kotlin app, a paged native UI, the system WebView for documents and Media3 for playback. Keep the protocol and cache interfaces independently testable on the JVM. Load the viewer and player only on demand. A small optional helper can provide verified file manifests and ranges. The base connection requires no new public listener or cloud relay.

Only planning and protocol investigation are complete. There is no Android build, helper binary or release yet. The name, Android stack and numeric budgets are proposals.
