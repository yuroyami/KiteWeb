# KiteWeb

A web view for Kotlin Multiplatform with its own engine. It does not use the web view of the system.

<sub>AI tools write much of the code, tests and documentation in this project, under the
direction and review of its author.</sub>

[![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

## State

KiteWeb is being built, and nothing is published to Maven Central. It runs pages with their scripts and shows them in a
Compose view. The view has run in tests on the JVM only, so nobody has scrolled it on a phone yet, and the Android and Apple
builds are unchecked.

```kotlin
val web = KiteWebEngine(KiteWebStorage.inMemory(), Foreign.NoScripts) {
    app("shop") { path -> readAsset(path) }   // app://shop/...
    scripts(QuickJs)
    loader(KtorLoader())
}

@Composable
fun Shop() {
    val state = rememberKiteWebViewState(web, "app://shop/index.html")
    KiteWebView(state, Modifier.fillMaxSize())
}
```

| Module | What works |
|---|---|
| `kiteweb-base` | URLs, encodings, MIME types, host names, origins, public suffixes |
| `kiteweb-dom` | the page tree, the HTML and XML parsers, selectors, ranges |
| `kiteweb-css` | the CSS parser, the cascade, computed styles and the values between two styles for animations |
| `kiteweb-script` | QuickJS in a cage: one block of memory that scripts cannot leave |
| `kiteweb-protocol` | the messages between a page and the app around it |
| `kiteweb-layout` | boxes, lines, flex, grid, tables, columns and fonts: styled elements become boxes with a size and a place |
| `kiteweb-paint` | drawing: display lists, SVG, form controls, filters, hit tests, and a rasterizer in plain Kotlin |
| `kiteweb-testkit` | what the tests share, such as the fonts of the system; JVM only so far |
| `kiteweb-engine` | a page without a view: scripts, style sheets, events, timers, fetch, forms, custom elements, frames, pictures, network fonts, animations, dialogs, popovers, fullscreen, Canvas 2D, workers, IndexedDB, and the sizes that scripts read |
| `kiteweb-media` | `video` and `audio` of the app's own pages, played by KitePlayer; an app adds it when it needs it |
| `kiteweb-hyphenation` | where words may be cut, for 71 languages; an app ships only those it names |
| `kiteweb-host` | the app's side: which pages are its own, network rules, CORS, cookies, cache, storage, databases, history, downloads, questions, pictures of pages without a window, and typed calls between a page and Kotlin |
| `kiteweb-net` | loading over the network with Ktor |
| `kiteweb-compose` | the view for Compose Multiplatform: drawing, scrolling, zoom, touch, mouse, keyboard, selection, popups, the bar of foreign pages, and names, roles and actions for screen readers |
| `kiteweb-core` | the engine, the host, scripts and the network in one dependency, for programs without a view |
| `kiteweb` | the same with the Compose view, for the targets of Compose |

The tree works alone, without a view and without scripts:

```kotlin
KiteDocument.parse(html).querySelector("h1")?.textContent
```

[wpt/results](wpt/results) lists what passes of the Web Platform Tests.

[Issue 1](https://github.com/yuroyami/KiteWeb/issues/1) holds the plan: what KiteWeb promises, how it works inside, and
the order of work.

## Why

The web view libraries for Compose Multiplatform wrap a different browser engine on each platform: Android WebView,
WKWebView on iOS and Chromium on desktop. KiteWeb is one engine, so a page runs on the same code on every platform.

## Planned

- It opens any address. Not every site will work, and each release will list how 200 big sites do.
- A page is a part of the Compose tree. It clips, scrolls with its parents and can take the height of its content.
- A composable can stand inside a page of your app, at the place of an element.
- Kotlin and the pages of your app exchange typed messages.
- A page runs without a window, for tests, pictures and servers.

## License

Apache 2.0. [NOTICE](NOTICE) lists the sources of the data tables and algorithms.
