# Module kiteweb-host

The half of KiteWeb that belongs to the app. A `KiteWebEngine` holds what the pages share: which addresses are pages of
the app, cookies, storage, cache and the network. A `KiteWebPage` is one tab with its history, its questions to the
person and the functions that the app gives to pages of its own.

Every request of a page passes here, and the rules of the web are applied here: redirects, CORS, cookies, mixed content
and private addresses. A `KiteWebLoader` below only sends bytes.

A page works without a window too, for tests, pictures and servers:

```kotlin
web.open("app://shop/invoice.html").let { page -> file.writeBytes(page.snapshot(width = 1280).png); page.close() }
```
