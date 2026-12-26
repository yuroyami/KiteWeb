# Module kiteweb-base

What every other part of KiteWeb stands on: URLs, encodings, MIME types, host names and origins.

```kotlin
val url = KiteUrl.parse("../b?q=1", "https://example.com/a/c")
println(url?.href())                                   // https://example.com/b?q=1
println(KiteOrigin.parse("https://help.example.co.uk")?.site)   // https://example.co.uk
```

- `KiteUrl` is the URL record and parser of the WHATWG URL Standard.
- `WebEncoding` and `WebDecoder` are the Encoding Standard. `EncodingSniffer` finds the encoding of a page.
- `KiteOrigin` is the origin of a page, and `PublicSuffixes` knows which part of a host is registered.

# Package io.github.yuroyami.kiteweb.base

URLs, encodings, MIME types, host names and origins.
