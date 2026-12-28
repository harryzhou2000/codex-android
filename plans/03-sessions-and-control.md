# 03 · Sessions and controls

## Find a session

The home screen shows a host selector, search field, sort menu and collapsible projects. Each row has a title, last activity, agent or side-chat marker, runtime state and a separate access indicator. Keep the selected host and project visible in search, in the thread header and above the composer.

- Key each actionable conversation by `(profile, thread.id)`. A `sessionId` may group a whole tree. Use it for context, never as the write target. Scope every cached page, draft, read position, pending operation and goal to the exact thread.
- Prefer paged `project/list` with project names and roots plus `thread/list` filtered by `projectId` where supported. Otherwise group locally by returned project ID, then by normalized host-side working directory. Keep worktrees and same-named directories distinct, permit manual grouping and show unassigned entries. Preserve the original spelling for display.
- Start with non-archived interactive sessions for the current account and all providers. Request `currentAccountOnly: true` and `modelProviders: []` on the baseline. Never silently broaden account scope on older servers. Keep archived and subagent views discoverable. Treat omitted and null filters distinctly.
- Default to recent activity, with updated, created, ascending/descending and local title order. Use `recency_at`, `updated_at` or `created_at` when supported. Paginate using opaque cursors and unchanged filters, deduplicate IDs across changing pages, and reset on a new sort or query. Mark local sorts over incomplete data.
- Search titles with `thread/list.searchTerm`. Offer content snippets via `thread/search` if available, and filter the returned threads by project locally when required. Search cached names, paths, previews and saved messages offline. Label coverage. Debounce input, cancel stale queries and ignore results arriving for an earlier host or filter.

## Navigate the conversation tree

Use a breadcrumb and a related-chats drawer with separate **Subagents**, **Side chats** and **Fork origin** sections. A spawn card or activity link opens the child directly. Android Back returns to the exact originating item, preserving parent scroll position and unsent text. A search hit can open a child without first loading its parent.

| Relationship | How to discover it |
| --- | --- |
| Spawned agent | On supported servers page `thread/list` with `parentThreadId` for direct children or `ancestorThreadId` for descendants. Check `parentThreadId`, nickname, role and source. Also collect `subAgentActivity.agentThreadId` and `collabAgentToolCall.receiverThreadIds` as navigation hints. A receiver alone does not prove parentage. |
| Saved side chat | Query `thread/list` separately with `attachedToThreadId`. Require the returned attachment edge. The TUI source marker is `threadSource == "tui_side_chat"`. Label other attachments generically and allow opening them. Use `includeAttachedThreads` for title search when supported. |
| Ordinary fork | Use `forkedFromId` for a link to the origin. Fork ancestry, attached ownership and subagent parentage are independent. |
| Temporary or older session | Show accessible live IDs and cached links as partial results. Do not promise discovery of another client's ephemeral side chat. If unavailable, keep its link and explain why. |

Never combine the three relation filters. Verify experimental support and returned edges because older servers can ignore unknown filters. Avoid unbounded recursive queries. Expand on demand, track visited IDs and handle cycles, missing parents, archived children and concurrent renames. Provide a cached fallback using known parent links and explicit subagent source filters. No direct reads of private rollout logs are needed.

Keep one active composer. Switching threads detaches its pending UI, never retargets requests and never transfers an approval. A read-only subagent may be inspected even when direct input is prohibited. Offer **Back to parent** instead of redirecting text to it.

## Read, join and detect locks

Browsing uses `thread/read` for metadata and `thread/turns/list` or `thread/items/list` for paged history. Start at the latest page. Load older items on scroll. Defer large command output when a retrieval path exists. Fall back to bounded legacy history on older servers. Merge deltas by thread, turn and item ID. Completed items and refreshed snapshots supersede partial buffers. While detached, show the last refresh time.

**Join** uses `thread/resume` deliberately with the thread ID and no settings overrides. On a cold thread, resuming can acquire writer ownership, restart queued work or restore a goal. Explain these effects before joining. Do not resume an entire list to discover locks. Release subscriptions with `thread/unsubscribe` when no longer needed, without interrupting host work.

| Access indicator | Evidence and action |
| --- | --- |
| Unchecked | Listing, cached metadata or an unloaded session. Read history, allow an explicit Join when connected. |
| Joined | Successful resume on the current daemon connection. Enable only supported, permitted actions. A running turn may be steerable. |
| Locked elsewhere | The baseline returns `-32600` with `thread <requested-id> already has an active writer` on a conflicting resume. Match both the code and thread-specific text for this version. Prefer a typed reason if added. Keep history and drafts, disable writes and offer **Retry join**. |
| Input restricted | The server reports `canAcceptDirectInput: false` or a specific policy rejection, for example a managed subagent. Explain the restriction separately from writer ownership. |
| Offline or uncertain | Clear live authority on disconnect, unsubscribe or thread close. Keep last observation with a timestamp, refresh on explicit reconnect and never force-unlock. |

Display runtime status independently using `notLoaded`, `idle`, `active`, `systemError` and the waiting-on-approval or waiting-on-input flags. A loaded thread can be shared by multiple clients of one daemon. Lock file existence, a busy turn and a generic RPC failure cannot establish writer conflict. The current schema has no authoritative list-wide writer-lock flag. A future daemon capability could supply read-only lock information for visible rows. Until then, show known conflicts and unknowns accurately.

## Thread header and context

Keep a compact header visible while reading and composing. Show the selected host, project, shortened thread ID with a **Copy full ID** action, model, effort, permission mode and context usage. Tapping opens a detail sheet with the full `thread.id`, working directory, provider, live or cached status, access details and exact token counts. Label `sessionId` and active turn ID separately. Switching to a child replaces every value with that child's data or a placeholder.

- Consume `thread/tokenUsage/updated` by thread ID and turn ID. For example, a last usage of 48,000 and a window of 200,000 displays **48k / 200k · 24% used**. Use `tokenUsage.last.totalTokens` and a positive `tokenUsage.modelContextWindow`. The raw ratio can differ from the TUI's adjusted remaining percentage. Show `tokenUsage.total` separately as cumulative usage.
- If no window is available, show the last known count without a ratio. If no usage has arrived, show **Unknown**. Mark cached values stale after disconnect. Accept a replay on join without adding it to previous totals. Reject older snapshots superseded by a newer live event.
- Indicate compaction on the timeline. Invalidate stale estimates after compaction, a model change or reroute. A smaller subsequent token count is valid. Never substitute a goal budget or account rate limit for context capacity.

## Change model, effort and permissions

1. **Inspect.** Use `thread.model`, `modelProvider` and `reasoningEffort` as the saved or last-known selection when browsing. On Join take the effective values from the resume response. Follow `thread/settings/updated.threadSettings` for future settings, including changes from desktop. Show `model/rerouted` separately for the affected turn. Do not join a detached thread just to populate controls.
2. **Choose.** Page `model/list` for the selected provider. Show model names, available input modalities and only the selected model's `supportedReasoningEfforts`. When changing models, preserve a supported effort or present the model's default for confirmation. Retain an unknown current model as read-only. Revalidate attached media on any selection change.
3. **Set scope.** Default to **Future turns in this thread**. On supporting daemons send only changed fields via `thread/settings/update` with `threadId`, `model` and/or `effort`. The reply is empty. Reconcile with the authoritative settings notification. For **Current turn only**, use `turn/settings/update` with the exact `turnId` and supported model or effort fields. Handle `targetUnavailable` without redirecting the request to a different turn. An applied change affects subsequent work and cannot rewrite completed steps.
4. **Permissions.** Show the named profile when available plus the effective file access, writable roots, network access, approval policy and reviewer. Page `permissionProfile/list` for the thread's `cwd`. Respect each profile's `allowed` flag and the restrictions from `configRequirements/read`. Hide or disable disallowed choices. Display unknown or custom configurations accurately. A change in approval prompts alone does not define sandbox access.
5. **Apply.** Show a before-and-after summary, including any increase in access. Require explicit confirmation for a broader scope. Set a named profile through `permissions` or a supported legacy `sandboxPolicy`, never both. Send an `approvalPolicy` or `approvalsReviewer` only if deliberately changed and allowed. Scope permission mode changes to future thread work. The active-turn endpoint cannot replace the sandbox or approval policy. Never edit global host config or silently weaken restrictions.
6. **Recover.** Keep the last confirmed selection visible while pending. On rejection, concurrent edits, lost acknowledgement or a missing event, mark it unconfirmed and refresh before retrying. Disable writes on detached, locked or restricted sessions. If independent settings updates are unavailable, offer a supported `turn/start` override only together with an explicit message send. Explain that overrides can persist. Do not send dummy turns or imply that steer and queue carry their own settings.

## Compose and reconcile

The composer accepts Markdown and [media uploads](01-rendering-and-cache.md#upload-from-android). Keep pending attachments visible through upload, queueing and delivery. Formatting and playback work inline for outgoing and incoming messages, including messages restored from history.

| Intent | RPC and behavior |
| --- | --- |
| Send now | Recheck current thread and idle state. Use `turn/start` with a fresh `clientUserMessageId`. This version can steer if a concurrent turn wins the race. Expose that possibility and reconcile the actual turn ID. |
| Queue | Use `thread/queue/add` with thread ID, input and a unique client message ID. The daemon owns ordering and dispatch. A queued item can run immediately when idle. Show server confirmation or an uncertain result, never a false success. |
| Manage queue | Page `thread/queue/list`. Edit or remove by `queuedSubmissionId`, reorder by the full ordered ID list and refresh on `thread/queue/changed`. Only offer `thread/queue/start` for a joined idle thread. Re-read after a competing dispatch or edit. |
| Steer current turn | Send `turn/steer` with the selected live `expectedTurnId`, thread ID, input and client message ID. On completion, mismatch or a non-steerable review or compaction, retain the draft and let the user choose again. Never silently turn a failed steer into a new turn. |
| Interrupt | Use `turn/interrupt` only from a separate confirmed action tied to the displayed turn. Re-read the queue afterwards. |

Process one mutation at a time per thread. Persist minimal pending intent and correlation ID before sending. After a lost acknowledgement, match the ID against queued items and user messages in history. A missing ID is inconclusive. Show **Delivery unknown** and require a deliberate retry. If queue support is disabled, offer a clearly labeled on-device draft list with manual send. It cannot run while disconnected.

Surface server requests for approvals or user input in the initiating thread. Require deliberate decisions and drop stale prompts on resolution or disconnect. Until a request type has a tested handler, do not advertise support. Fail safely and direct the user to a compatible client.

## Goals

Show a per-thread goal card using `thread/goal/get` and the updated/cleared notifications. Include objective, status, elapsed time, tokens used and optional token budget. Show **No goal**, **Unavailable** and **Offline snapshot** distinctly.

- Create or edit via `thread/goal/set`. Send only changed fields with `origin: "user"` for explicit user actions. Validate the objective and budget and respect host limits. Make clear that activating a goal can start work immediately.
- Offer pause, resume and complete where permitted. Display blocked, usage-limited and budget-limited states with the host explanation when available. Do not fabricate a client-side scheduler or modify a goal because the phone went offline.
- Confirm `thread/goal/clear` against the displayed host, thread and objective. Re-read before changing a stale goal and after any uncertain result. If a concurrent update changed its content, show the difference before resubmission. This check does not guarantee atomic compare-and-set.
