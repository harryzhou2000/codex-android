# Android architecture options

**Recommendation.** Keep the app shell, session timeline, composer, SSH and storage native. Use Android's installed WebView provider inside the app for HTML and rich document previews. Users get an embedded page without downloading another browser engine with the APK. A phone's preferred browser and its WebView provider can be different.

## Where to render

| Option | What ships in the app | Good fit | Main cost |
| --- | --- | --- | --- |
| Kotlin and Compose with system WebView on demand | Native UI, Markdown parser, AndroidX WebKit integration and Media3 | Long chats, inline attachments, reliable offline files and HTML reports | Need to test the native and HTML renderers against the same examples |
| Native shell with one system WebView for a whole transcript | A local HTML/CSS/JS application plus native transport and storage | Rich tables, math, syntax highlighting and a shared web UI | Long document memory, scroll anchoring, text selection, keyboard behavior and a security-sensitive native messaging boundary |
| Native app opening Custom Tabs | Integration with a compatible browser installed by the user | Ordinary external links and browser-managed logins | Browser controls navigation and state. It cannot serve as an inline message renderer or reliably consume the app's private offline asset map |
| Bundle a browser engine such as GeckoView | A separate engine, native libraries and a compatible UI layer | A required browser feature or controlled engine version unavailable on supported system WebViews | Larger package and more memory, ABI testing and responsibility for shipping engine security updates |
| Browser-only web client | Web UI and a host-side gateway | Reuse from a desktop or a phone without installing an APK | A normal web page cannot open raw SSH sockets or directly use a non-exportable Android Keystore SSH key. It adds a gateway and changes the direct-SSH design |

A bundled engine and an embedded view are independent choices. System WebView already embeds Chromium-based rendering. Its provider usually updates separately from the app. Check availability and required features at runtime. If unavailable, keep chat, inline media, source view and SSH usable.

## Proposed division of work

| Surface | Implementation |
| --- | --- |
| Host picker, projects, search, related chats, thread status and composer | Compose. Native confirmation sheets for key enrollment, permission changes, sending files and starting a relay. |
| Conversation | A lazy list of stable message blocks. Parse Markdown once per changed block. Render formatted sent and received messages, inline images, audio controls and video posters with native views. Keep one active player and transfer it between the row and full screen. |
| HTML report or expanded Markdown document | One on-demand WebView via Compose `AndroidView`. Use a custom `WebViewAssetLoader` handler to map opaque HTTPS URLs to approved, verified objects. Intercept unrecognized requests with a denial. Preserve document-relative assets and anchors. |
| Live project page | A separate disposable WebView environment behind the [approved SSH forward](02-ssh-and-relay.md#host-local-urls). Keep its storage, scripts and network rules away from offline reports and the transcript. |
| External HTTPS link | After user action, prefer a Custom Tab or the browser. Never send private asset URLs or daemon credentials to that browser. |

The cache belongs to the app. A WebView HTTP cache can be evicted, varies by provider and cannot enforce the required cross-message content identity. Native and web views read the same verified files through narrow interfaces. No JavaScript in an artifact can invoke SSH, enumerate blobs, read a key or submit a turn. The static viewer blocks active content. An active page requires a separate, explicit trust decision.

WebView proxy overrides can affect all WebViews in an app. Never switch a global proxy around concurrent previews. Prove isolation on the minimum supported OS and WebView versions or disable that relay mode. Verify the network boundary with a phone-loopback canary.

## How to decide between the first two options

Build the same synthetic conversation with 1,000 messages, streaming edits, CJK text, nested Markdown, a wide table, 30 images, two audio clips and a video. Compare first meaningful paint, peak process memory including WebView processes, dropped frames, selection and copy behavior, rotation, accessibility, and restoring an exact item after visiting a side chat.

Start with the native list. If fidelity is insufficient, prototype a single virtualized transcript WebView using only app-owned templates and sanitized data. Never create a WebView per message. Expose a small typed message channel limited to the trusted app origin, separate from arbitrary reports. Keep keys, RPCs, permission decisions and file resolution in Kotlin in either case.

## Platform references

- [Android web content options](https://developer.android.com/develop/ui/views/layout/webapps), [WebView](https://developer.android.com/develop/ui/views/layout/webapps/webview) and [loading local content](https://developer.android.com/develop/ui/views/layout/webapps/load-local-content)
- [WebView proxy override scope](https://developer.android.com/reference/androidx/webkit/ProxyController) and [Custom Tabs](https://developer.chrome.com/docs/android/custom-tabs)
- [Media3 ExoPlayer](https://developer.android.com/media/media3/exoplayer) and [GeckoView](https://mozilla.github.io/geckoview/)
