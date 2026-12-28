# Codex app-server protocol baseline

Investigated with **codex-cli 0.177.4** on Windows, 2026-12-28. The mobile client must adapt to the daemon on each host. A local CLI and a running daemon may differ.

## What was tested

- Generated both default and experimental TypeScript definitions from the installed CLI and compared method names and fields. No generated bundle needs to ship with the Android app.
- Started an isolated Windows `codex app-server --listen unix://<private-socket-path>` using a disposable Codex home. Connected a local `codex app-server proxy --sock <private-socket-path>` through a binary duplex stream. A standard WebSocket client upgraded at `/` with compression off, initialized and received `platformOs: "windows"`. The private socket was placed in a server-created subdirectory.
- On the empty test home, `thread/list` and `project/list` returned zero rows. Combining attachment and parent filters returned the expected `-32600` validation error. A queue list for a nonexistent test ID reported a missing rollout. That response demonstrates routing only.
- No real sessions were joined or mutated. This probe did not exercise Android, an actual SSH connection, a managed daemon lifecycle, media playback, the helper, forwarding, a populated queue or either Unix host OS.

## Reproduce the contract check

Use empty temporary output directories. Compare `ClientRequest.ts`, `ServerNotification.ts`, `ServerRequest.ts`, `InitializeCapabilities.ts` and the relevant `v2` types for each supported CLI.

```sh
codex --version
codex app-server proxy --help
codex app-server generate-ts --out ./default-schema
codex app-server generate-ts --experimental --out ./experimental-schema
```

For the runtime probe, use a fresh test home, a private socket and two processes as described above. Send these as **separate WebSocket text messages**. Wait for the successful initialization response before sending the notification. Match later replies by ID while handling interleaved notifications.

```json
{"method":"initialize","id":1,"params":{"clientInfo":{"name":"android_planning_probe","version":"0.1"},"capabilities":{"experimentalApi":true,"requestAttestation":false}}}
```

```json
{"method":"initialized"}
```

```json
{"method":"thread/list","id":2,"params":{"currentAccountOnly":true,"modelProviders":[],"limit":1,"sortKey":"updated_at","sortDirection":"desc"}}
```

```json
{"method":"project/list","id":3,"params":{"limit":1}}
```

Close the WebSocket and stop only the isolated test processes. For an actual SSH connection, run the fixed proxy command on the remote host against its existing daemon. The SSH session carries the WebSocket upgrade and frames directly. Newline-framed stdio JSON would use a different transport.

## Method coverage

| Capability | Default definitions in 0.177.4 | With experimental opt-in |
| --- | --- | --- |
| List and search | `thread/list`, title substring, cwd, archive, source, sort, cursor, returned `projectId` and `parentThreadId` | `project/list`, project filter, `thread/search`, relation filters, `attachedToThreadId`, `canAcceptDirectInput` |
| Read and join | `thread/read`, `thread/turns/list`, `thread/items/list`, `thread/resume`, `thread/unsubscribe` | `thread/items/read`, initial turns page and additional metadata |
| Send and steer | `turn/start`, `turn/steer`, `turn/interrupt` | Queue add, list, update, delete, reorder and start under `thread/queue/` |
| Goals | `thread/goal/get`, `thread/goal/set`, `thread/goal/clear` | Availability still depends on host features and the thread |
| Files | `fs/getMetadata`, `fs/readFile` returns `dataBase64` | No general content digest and byte-range contract assumed |

Presence in generated types is evidence of the protocol surface. Probe read-only capabilities and inspect actual replies. `initialize` does not return a complete method registry. Cache observations only for the active connection. Distinguish unsupported methods, disabled features, bad parameters, account restrictions and temporary failures. If the opt-in handshake fails, reconnect in default mode. Avoid testing availability with mutations.

The queue change notification carries only `threadId` and also appears in default definitions. It is insufficient evidence of queue RPC support. Older daemons may accept unknown filters and return unrelated rows. The TUI tests the mutually exclusive `attachedToThreadId` and `parentThreadId` filters on a one-row read. On this baseline the response is `-32600` with `attachedToThreadId cannot be combined with parentThreadId or ancestorThreadId`. Always validate returned edges as well.

## Versioned source evidence

The links below pin the upstream tag used for inspection. Recheck them alongside generated types when upgrading.

- [Proxy byte relay](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/cli/src/app_server_proxy.rs) and [control socket WebSocket upgrade](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/app-server-transport/src/transport/unix_socket.rs).
- [Writer ownership](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/rollout/src/writer_lock.rs), [conflicting resume test](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/app-server/tests/suite/v2/thread_resume.rs) and [direct-input policy](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/app-server/src/request_processors/thread_input.rs).
- [Side-chat discovery and filter probe](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/tui/src/app_server_session/side_chat_history.rs) and [thread source markers](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/protocol/src/protocol.rs).
- [Queue dispatch tests](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/app-server/tests/suite/v2/thread_queue.rs), [start and steer implementation](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/app-server/src/request_processors/turn_processor.rs) and [goal handling](https://github.com/openai/codex/blob/rust-v0.177.4/codex-rs/app-server/src/request_processors/thread_goal_processor.rs).
