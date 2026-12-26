# Module kiteweb-dom

The page tree. It works alone, without a view and without scripts.

```kotlin
val page = KiteDocument.parse(html, url = "https://example.com/")
page.title
page.querySelector("h1")?.textContent
page.querySelectorAll("a[href]").map { it.getAttribute("href") }
page.toHtml()
```

`KiteDocument.parse` reads any text as the HTML standard says, so it never fails. `KiteDocument.parseXml` reads XHTML,
SVG and other XML, and throws `KiteXmlException` with the line when the text is not well formed.
