# Module kiteweb-media

Plays the `video` and `audio` elements of the app's own pages with [KitePlayer](https://github.com/yuroyami/KitePlayer).

```kotlin
val web = KiteWebEngine {
    app("shop") { path -> Res.readBytes("files/shop$path") }
    media(KitePlayerMedia())
}
```

The bytes of a video come through the network of KiteWeb, with the cookies and the rules of the page. Its pictures never enter the
half that runs the page: the view puts the player at the place of the element, and clips, turns and covers it as the page says.
Foreign pages play nothing.

This artifact is separate because KitePlayer brings FFmpeg, which has a license of its own. Read
[App size and licensing](https://github.com/yuroyami/KitePlayer/blob/main/docs/app-size-and-licensing.md) before you ship it. On the web
and on Android, KitePlayer also needs what its [setup page](https://github.com/yuroyami/KitePlayer/blob/main/docs/setup.md) lists.

# Package io.github.yuroyami.kiteweb.media

The player for pages.
