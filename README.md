# KiteWeb

A web view for Kotlin Multiplatform with its own engine. It does not use the web view of the system.

<sub>AI tools write much of the code, tests and documentation in this project, under the
direction and review of its author.</sub>

[![Kotlin](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)

## State

KiteWeb is in design. There is no code yet, and nothing is published to Maven Central. The composable that shows a page
will be named `KiteWebView`.

## Why

The web view libraries for Compose Multiplatform wrap a different browser engine on each platform: Android WebView,
WKWebView on iOS and Chromium on desktop. KiteWeb is one engine, so a page gets the same layout on every platform.

## License

Apache 2.0. [NOTICE](NOTICE) lists the sources of the data tables and algorithms.
