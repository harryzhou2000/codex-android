# Codex for Android over SSH

Planning repository for a small Android client that connects to an existing Codex app-server daemon on Linux, Windows or macOS. Each host keeps its own account, tools, files and running work. The phone needs SSH access. It never needs a copy of the host's Codex credentials.

**First milestone** — send a Markdown message with images, audio and a video in a test conversation. See the formatted message and embedded media immediately in the timeline. Read the reply as it streams, open an HTML report, play and seek, then reopen the same material in airplane mode. Identical bytes referenced by a side chat should occupy one cache entry within that host profile. Changing a file in place must produce a new version.

## Plans

| Plan | Decisions and acceptance criteria |
| --- | --- |
| [Android architecture options](plans/architecture.md) | Compare native UI with system WebView, a web-first transcript, Custom Tabs and a bundled browser engine. |
| [01 · Documents, media and storage](plans/01-rendering-and-cache.md) | Render messages inline, upload images, audio and video, preview documents and manage offline storage. |
| [02 · SSH, keys and local URLs](plans/02-ssh-and-relay.md) | Connect to the shared daemon, protect credentials, fetch files and open a host's localhost service through SSH. |
| [03 · Sessions and controls](plans/03-sessions-and-control.md) | Browse projects, subagents and side chats. See locks, thread ID and context. Change model, effort and permissions, queue or steer messages and manage goals. |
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

Start with one Kotlin app, native Markdown and inline media in a paged Compose timeline, the system WebView for documents and Media3 for playback. Keep the protocol and cache interfaces independently testable on the JVM. Load the viewer and player only on demand. A small optional helper can provide verified file manifests and ranges. The base connection requires no new public listener or cloud relay.

Only planning and protocol investigation are complete. There is no Android build, helper binary or release yet. The name, Android stack and numeric budgets are proposals.
