# Features

This table is written by `tools/feature_table.py` from the results in `wpt/results`. Do not change it by hand.

*Supported* means at least as good as the weakest of Chrome, Firefox and Safari in the public tests of the feature. 90% of the best browser is always enough, and less than half never is. *Partial* means at least half of the best browser, and less is *missing*. *Own tests* are features with fewer than five public tests. *Not measured* means that fewer than four of five public tests ran.

| State | Features |
|---|---|
| supported | 75 |
| partial | 83 |
| missing | 22 |
| not measured | 188 |
| own tests | 238 |
| all | 606 |

| Feature | State | KiteWeb | Browsers | Public tests |
|---|---|---|---|---|
|  (`a`) | not measured |  | 0 of 16 | 16 |
|  (`abbr`) | own tests |  |  | 0 |
| Abortable fetch (`abortable-fetch`) | not measured |  | 0 of 15 | 15 |
| AbortController and AbortSignal (`aborting`) | not measured |  | 6 of 10 | 10 |
| AbortSignal.any() (`abortsignal-any`) | own tests |  |  | 2 |
| AbortSignal.timeout() (`abortsignal-timeout`) | own tests |  |  | 0 |
| Absolute positioning (`absolute-positioning`) | partial | 69% | 78% to 99% | 89 |
| accesskey (`accesskey`) | own tests |  |  | 2 |
|  (`address`) | own tests |  |  | 0 |
| Alerts (`alerts`) | own tests |  |  | 0 |
| align-content in block layouts (`align-content-block`) | supported | 64% | 59% to 96% | 37 |
| all (`all`) | not measured |  | 14 of 30 | 30 |
| animation-composition (`animation-composition`) | own tests |  |  | 2 |
| Animations (CSS) (`animations-css`) | partial | 79% | 89% to 95% | 127 |
| appearance (`appearance`) | not measured |  | 18 of 25 | 25 |
| ARIA attribute reflection (`aria-attribute-reflection`) | own tests |  |  | 1 |
| Array (initial support) (`array`) | own tests |  |  | 0 |
| Array at() (`array-at`) | own tests |  |  | 0 |
| Array by copy (`array-by-copy`) | own tests |  |  | 0 |
| Array copyWithin() (`array-copywithin`) | own tests |  |  | 0 |
| Array fill() (`array-fill`) | own tests |  |  | 0 |
| Array find() and findIndex() (`array-find`) | own tests |  |  | 0 |
| Array findLast() and findLastIndex() (`array-findlast`) | own tests |  |  | 0 |
| Array flat() and flatMap() (`array-flat`) | own tests |  |  | 0 |
| Array.from() (`array-from`) | own tests |  |  | 0 |
| Array.fromAsync() (`array-fromasync`) | own tests |  |  | 0 |
| Array grouping (`array-group`) | own tests |  |  | 0 |
| Array includes() (`array-includes`) | own tests |  |  | 0 |
| Array.isArray() (`array-isarray`) | own tests |  |  | 0 |
| Array iteration methods (`array-iteration-methods`) | own tests |  |  | 0 |
| Array iterators (`array-iterators`) | own tests |  |  | 0 |
| Array.of() (`array-of`) | own tests |  |  | 0 |
| Array splice() (`array-splice`) | own tests |  |  | 0 |
|  (`article`) | own tests |  |  | 0 |
|  (`aside`) | own tests |  |  | 0 |
| aspect-ratio (`aspect-ratio`) | partial | 72% | 96% to 99% | 274 |
| Async functions (`async-await`) | own tests |  |  | 0 |
| Async clipboard (`async-clipboard`) | not measured |  | 0 of 27 | 27 |
| Async generators (`async-generators`) | own tests |  |  | 0 |
| Async iterators and the for await..of loop (`async-iterators`) | own tests |  |  | 0 |
| attr() (content only) (`attr-contents`) | supported | 98% | 99% to 100% | 83 |
|  (`audio`) | not measured |  | 3 of 23 | 23 |
| autofocus (`autofocus`) | not measured |  | 0 of 30 | 30 |
| Autonomous custom elements (`autonomous-custom-elements`) | not measured |  | 0 of 86 | 86 |
| AVIF (`avif`) | own tests |  |  | 2 |
|  (`b`) | own tests |  |  | 2 |
| ::backdrop (`backdrop`) | not measured |  | 6 of 22 | 22 |
| background (`background`) | supported | 99% | 92% to 100% | 161 |
| background-blend-mode (`background-blend-mode`) | not measured |  | 2 of 6 | 6 |
| background-clip (`background-clip`) | partial | 85% | 96% to 100% | 31 |
| background-color (`background-color`) | partial | 75% | 95% to 100% | 81 |
| background-image (`background-image`) | partial | 84% | 87% to 100% | 59 |
| background-origin (`background-origin`) | supported | 100% | 86% to 100% | 25 |
| background-position (`background-position`) | supported | 96% | 86% to 100% | 152 |
| background-repeat (`background-repeat`) | supported | 100% | 96% to 100% | 55 |
| background-size (`background-size`) | supported | 98% | 66% to 98% | 267 |
| BarProp (`barprop`) | own tests |  |  | 2 |
|  (`base`) | not measured |  | 1 of 57 | 57 |
| Base64 encoding and decoding (`base64encodedecode`) | own tests |  |  | 2 |
|  (`bdi`) | not measured |  | 0 of 17 | 17 |
|  (`bdo`) | own tests |  |  | 4 |
| Beacons (`beacons`) | not measured |  | 0 of 17 | 17 |
| ::before and ::after (`before-after`) | not measured |  | 5 of 7 | 7 |
| BigInt (`bigint`) | own tests |  |  | 0 |
| BigInt64Array (`bigint64array`) | own tests |  |  | 0 |
|  (`blockquote`) | own tests |  |  | 0 |
| BMP (`bmp`) | own tests |  |  | 0 |
|  (`body`) | own tests |  |  | 0 |
| Border images (`border-image`) | not measured |  | 73 of 102 | 102 |
| border-radius (`border-radius`) | not measured |  | 50 of 63 | 63 |
| Borders (`borders`) | supported | 91% | 97% to 100% | 674 |
| box-shadow (`box-shadow`) | not measured |  | 41 of 65 | 65 |
| box-sizing (`box-sizing`) | partial | 57% | 94% to 100% | 91 |
|  (`br`) | own tests |  |  | 2 |
| BroadcastChannel (`broadcast-channel`) | not measured |  | 14 of 22 | 22 |
| Brotli compression (`brotli`) | own tests |  |  | 0 |
|  (`button`) | not measured |  | 0 of 39 | 39 |
| calc() (`calc`) | supported | 96% | 94% to 100% | 74 |
| calc() keywords (`calc-constants`) | supported | 97% | 99% to 100% | 6 |
|  (`canvas`) | partial | 83% | 97% to 99% | 122 |
| 2D canvas (`canvas-2d`) | supported | 94% | 90% to 97% | 1061 |
| Canvas createConicGradient() (`canvas-createconicgradient`) | not measured |  | 8 of 11 | 11 |
| Canvas reset() (`canvas-reset`) | not measured |  | 66 of 111 | 111 |
| Canvas roundRect() (`canvas-roundrect`) | not measured |  | 112 of 168 | 168 |
| cap unit (`cap`) | own tests |  |  | 2 |
| caret-color (`caret-color`) | not measured |  | 0 of 13 | 13 |
| Cascade layers (`cascade-layers`) | partial | 76% | 95% to 100% | 23 |
| Case-insensitive attribute selector (`case-insensitive-attributes`) | own tests |  |  | 0 |
| ch unit (`ch`) | missing | 31% | 75% to 100% | 16 |
| Change event (`change-event`) | own tests |  |  | 4 |
| Channel messaging (`channel-messaging`) | supported | 90% | 96% to 100% | 62 |
| @charset (`charset`) | supported | 98% | 100% to 100% | 53 |
| checkVisibility() (`check-visibility`) | own tests |  |  | 1 |
|  (`cite`) | own tests |  |  | 0 |
| Classes (`class-syntax`) | own tests |  |  | 0 |
| clip-path (`clip-path`) | partial | 65% | 86% to 98% | 170 |
| Animatable clipping paths (`clip-path-animatable`) | supported | 79% | 64% to 97% | 82 |
| Clip path boxes (`clip-path-boxes`) | partial | 64% | 93% to 100% | 15 |
| Clipboard events (`clipboard-events`) | own tests |  |  | 4 |
|  (`code`) | own tests |  |  | 0 |
| Color (`color`) | partial | 62% | 67% to 100% | 24 |
| color() (`color-function`) | supported | 100% | 98% to 100% | 53 |
| color-gamut media query (`color-gamut`) | supported | 100% | 100% to 100% | 5 |
| color-mix() (`color-mix`) | partial | 87% | 94% to 100% | 17 |
| color-scheme (`color-scheme`) | not measured |  | 0 of 44 | 44 |
| COLRv0 (`colrv0`) | own tests |  |  | 0 |
| column-fill (`column-fill`) | missing | 39% | 43% to 99% | 187 |
| column-span (`column-span`) | partial | 53% | 70% to 98% | 144 |
| Composition events (`composition-events`) | own tests |  |  | 0 |
| Compression streams (`compression-streams`) | not measured |  | 0 of 74 | 74 |
| Conic gradients (`conic-gradients`) | supported | 67% | 67% to 100% | 18 |
| Console (`console`) | not measured |  | 0 of 18 | 18 |
| Constraint validation API (`constraint-validation`) | not measured |  | 0 of 55 | 55 |
| Constructed stylesheets (`constructed-stylesheets`) | supported | 92% | 86% to 98% | 14 |
| contain (`contain`) | partial | 70% | 100% to 100% | 11 |
| Inline-size containment (`contain-inline-size`) | partial | 88% | 94% to 100% | 17 |
| contain-intrinsic-size (`contain-intrinsic-size`) | missing | 11% | 100% to 100% | 59 |
| Layout containment (`contain-layout`) | partial | 81% | 99% to 100% | 71 |
| Paint containment (`contain-paint`) | supported | 95% | 99% to 100% | 84 |
| Size containment (`contain-size`) | partial | 63% | 96% to 100% | 97 |
| Style containment (`contain-style`) | partial | 48% | 86% to 95% | 46 |
| Container queries (size) (`container-queries`) | missing | 36% | 92% to 99% | 154 |
| Content (`content`) | partial | 73% | 84% to 98% | 94 |
| contenteditable (`contenteditable`) | not measured |  | 0 of 13 | 13 |
| Cookies (`cookies`) | partial | 71% | 74% to 96% | 70 |
| CORS (`cors`) | supported | 94% | 100% to 100% | 25 |
| counter-set (`counter-set`) | own tests |  |  | 2 |
| @counter-style (`counter-style`) | partial | 55% | 92% to 97% | 82 |
| Counters (CSS) (`counters`) | supported | 78% | 75% to 99% | 237 |
| createImageBitmap (`createimagebitmap`) | partial | 52% | 80% to 94% | 28 |
| Content Security Policy (CSP) (`csp`) | partial | 70% | 83% to 92% | 964 |
| CSS.escape() (`css-escape`) | own tests |  |  | 1 |
| CSS object model (`css-object-model`) | partial | 83% | 94% to 97% | 50 |
| CSS.supports() (`css-supports`) | partial | 76% | 90% to 100% | 7 |
| cubic-bezier() easing (`cubic-bezier-easing`) | own tests |  |  | 1 |
| currentColor (`currentcolor`) | supported | 85% | 92% to 92% | 13 |
| Custom properties (`custom-properties`) | partial | 88% | 97% to 99% | 247 |
|  (`data`) | own tests |  |  | 0 |
| Data URLs (`data-urls`) | not measured |  | 0 of 17 | 17 |
| Dataset (`dataset`) | not measured |  | 1 of 10 | 10 |
| Date (`date`) | own tests |  |  | 0 |
| Declarative shadow DOM (`declarative-shadow-dom`) | not measured |  | 0 of 26 | 26 |
| Dedicated workers (`dedicated-workers`) | partial | 84% | 93% to 100% | 156 |
| :default (`default`) | own tests |  |  | 1 |
|  (`del`) | own tests |  |  | 1 |
| Description list (`description-list`) | own tests |  |  | 3 |
| Destructuring (`destructuring`) | own tests |  |  | 0 |
|  (`details`) | not measured |  | 0 of 27 | 27 |
| Device orientation events (`device-orientation-events`) | not measured |  | 0 of 29 | 29 |
|  (`dfn`) | own tests |  |  | 0 |
|  (`dialog`) | not measured |  | 0 of 100 | 100 |
| dir (`dir`) | own tests |  |  | 0 |
| :dir() (`dir-pseudo`) | partial | 85% | 100% to 100% | 28 |
| dirname (`dirname`) | own tests |  |  | 4 |
| Display (`display`) | partial | 60% | 75% to 97% | 29 |
| display: flow-root (`display-flow-root`) | own tests |  |  | 4 |
| display: list-item (`display-list-item`) | own tests |  |  | 2 |
| display: table (`display-table`) | partial | 76% | 83% to 95% | 307 |
|  (`div`) | own tests |  |  | 1 |
| DOM (`dom`) | own tests |  |  | 0 |
| DOM Geometry (`dom-geometry`) | partial | 90% | 95% to 100% | 32 |
| dominant-baseline (`dominant-baseline`) | not measured |  | 1 of 32 | 32 |
| DOMParser (`domparser`) | not measured |  | 0 of 22 | 22 |
| download (`download`) | not measured |  | 0 of 5 | 5 |
| Drag and Drop (`draganddrop`) | not measured |  | 0 of 208 | 208 |
| dynamic-range media query (`dynamic-range`) | own tests |  |  | 1 |
| document.elementFromPoint() and document.elementsFromPoint() (`element-from-point`) | supported | 90% | 95% to 100% | 32 |
|  (`em`) | own tests |  |  | 0 |
| em unit (`em-unit`) | missing | 25% | 88% to 100% | 8 |
|  (`embed`) | not measured |  | 0 of 21 | 21 |
| :empty (`empty`) | own tests |  |  | 2 |
| enterkeyhint (`enterkeyhint`) | own tests |  |  | 0 |
| Error cause (`error-cause`) | own tests |  |  | 0 |
| Events (`events`) | partial | 79% | 94% to 95% | 109 |
| ex unit (`ex`) | partial | 67% | 100% to 100% | 6 |
| Exponential functions (CSS) (`exp-functions`) | supported | 97% | 97% to 100% | 6 |
| Exponentiation operator (`exponentiation`) | own tests |  |  | 0 |
| Fetch (`fetch`) | not measured |  | 0 of 623 | 623 |
| and (`fieldset`) | not measured |  | 0 of 84 | 84 |
| and (`figure`) | own tests |  |  | 3 |
| File API (`file`) | not measured |  | 0 of 114 | 114 |
| ::file-selector-button (`file-selector-button`) | own tests |  |  | 4 |
| filter (`filter`) | partial | 77% | 84% to 97% | 121 |
| ::first-letter (`first-letter`) | missing | 43% | 79% to 90% | 45 |
| ::first-line (`first-line`) | missing | 23% | 54% to 96% | 28 |
| fit-content (`fit-content`) | supported | 88% | 75% to 100% | 8 |
| Fixed positioning (`fixed-positioning`) | supported | 100% | 73% to 100% | 11 |
| Flexbox (`flexbox`) | partial | 86% | 90% to 99% | 1403 |
| Flexbox gap (`flexbox-gap`) | supported | 96% | 96% to 98% | 51 |
| float and clear (`float-clear`) | supported | 98% | 98% to 100% | 45 |
| Focus events (`focus-events`) | not measured |  | 2 of 13 | 13 |
| :focus-visible (`focus-visible`) | missing | 38% | 94% to 100% | 45 |
| :focus-within (`focus-within`) | partial | 82% | 96% to 100% | 23 |
| font-display (`font-display`) | own tests |  |  | 3 |
| @font-face (`font-face`) | not measured |  | 19 of 27 | 27 |
| font-family (`font-family`) | missing | 39% | 96% to 100% | 31 |
| System font (`font-family-system`) | missing | 25% | 38% to 100% | 8 |
| font-feature-settings (`font-feature-settings`) | not measured |  | 6 of 11 | 11 |
| font-kerning (`font-kerning`) | not measured |  | 6 of 11 | 11 |
| Font loading (`font-loading`) | not measured |  | 26 of 34 | 34 |
| font-optical-sizing (`font-optical-sizing`) | not measured |  | 2 of 5 | 5 |
| font-palette (`font-palette`) | partial | 61% | 86% to 100% | 59 |
| Font shorthand (`font-shorthand`) | not measured |  | 16 of 22 | 22 |
| font-size (`font-size`) | supported | 95% | 95% to 100% | 69 |
| font-stretch (`font-stretch`) | supported | 100% | 100% to 100% | 22 |
| font-style (`font-style`) | not measured |  | 20 of 27 | 27 |
| font-synthesis (`font-synthesis`) | not measured |  | 8 of 11 | 11 |
| font-synthesis-small-caps (`font-synthesis-small-caps`) | not measured |  | 4 of 6 | 6 |
| font-synthesis-style (`font-synthesis-style`) | not measured |  | 5 of 7 | 7 |
| font-synthesis-weight (`font-synthesis-weight`) | not measured |  | 5 of 7 | 7 |
| font-variant (`font-variant`) | not measured |  | 5 of 9 | 9 |
| font-variant-alternates (`font-variant-alternates`) | missing | 10% | 100% to 100% | 24 |
| font-variant-caps (`font-variant-caps`) | not measured |  | 8 of 12 | 12 |
| font-variant-east-asian (`font-variant-east-asian`) | not measured |  | 10 of 14 | 14 |
| font-variant-ligatures (`font-variant-ligatures`) | not measured |  | 11 of 15 | 15 |
| font-variant-numeric (`font-variant-numeric`) | not measured |  | 9 of 13 | 13 |
| font-variation-settings (`font-variation-settings`) | not measured |  | 4 of 15 | 15 |
| font-weight (`font-weight`) | supported | 100% | 100% to 100% | 23 |
| Forced colors (`forced-colors`) | not measured |  | 1 of 24 | 24 |
|  (`form`) | not measured |  | 0 of 79 | 79 |
| Form-associated custom elements (`form-associated-custom-elements`) | not measured |  | 0 of 26 | 26 |
| Form validity pseudo-classes (`form-validity-pseudos`) | not measured |  | 4 of 11 | 11 |
| Functions (`functions`) | own tests |  |  | 0 |
| Generators (`generators`) | own tests |  |  | 0 |
| Geolocation API (`geolocation`) | not measured |  | 0 of 23 | 23 |
| getComputedStyle() (`get-computed-style`) | partial | 79% | 94% to 96% | 16 |
| GIF (`gif`) | own tests |  |  | 0 |
| globalThis (`globalthis`) | own tests |  |  | 0 |
| Gradient interpolation (`gradient-interpolation`) | own tests |  |  | 3 |
| Gradients (`gradients`) | supported | 83% | 83% to 100% | 64 |
| Grid (`grid`) | partial | 76% | 94% to 100% | 1310 |
| Grid animation (`grid-animation`) | partial | 54% | 100% to 100% | 15 |
| hardwareConcurrency (`hardware-concurrency`) | own tests |  |  | 3 |
| :has() (`has`) | partial | 77% | 94% to 100% | 95 |
| Hashbang comments (`hashbang-comments`) | own tests |  |  | 0 |
| hashchange (`hashchange`) | not measured |  | 0 of 17 | 17 |
|  (`head`) | own tests |  |  | 0 |
| and (`header-footer`) | own tests |  |  | 0 |
| through (`headings`) | own tests |  |  | 1 |
|  (`hgroup`) | own tests |  |  | 0 |
| History (`history`) | not measured |  | 0 of 114 | 114 |
| Host (`host`) | not measured |  | 6 of 39 | 39 |
|  (`hr`) | not measured |  | 0 of 8 | 8 |
| HSL (`hsl`) | supported | 95% | 96% to 100% | 50 |
| HTTP Strict Transport Security (`hsts`) | own tests |  |  | 0 |
|  (`html`) | own tests |  |  | 0 |
| HTTP authentication (`http-authentication`) | not measured |  | 0 of 14 | 14 |
| HTTP/1.1 (`http11`) | own tests |  |  | 0 |
| HTTP/2 (`http2`) | own tests |  |  | 3 |
| HWB (`hwb`) | supported | 100% | 100% to 100% | 5 |
| Hyphenate character (`hyphenate-character`) | missing | 20% | 60% to 100% | 5 |
| Hyphenation (`hyphens`) | partial | 55% | 79% to 95% | 38 |
|  (`i`) | own tests |  |  | 0 |
| ic unit (`ic`) | supported | 92% | 92% to 100% | 13 |
|  (`iframe`) | not measured |  | 0 of 49 | 49 |
| Sandboxed iframes (`iframe-sandbox`) | not measured |  | 0 of 74 | 74 |
| srcdoc (`iframe-srcdoc`) | not measured |  | 0 of 12 | 12 |
| Image maps (`image-maps`) | not measured |  | 0 of 12 | 12 |
| image-orientation (`image-orientation`) | not measured |  | 34 of 43 | 43 |
| image-rendering (`image-rendering`) | not measured |  | 2 of 5 | 5 |
| image-set() (`image-set`) | partial | 59% | 100% to 100% | 39 |
| ImageBitmapRenderingContext (`imagebitmaprenderingcontext`) | not measured |  | 0 of 15 | 15 |
|  (`img`) | not measured |  | 0 of 65 | 65 |
| @import (`import`) | supported | 94% | 100% to 100% | 33 |
| Import maps (`import-maps`) | not measured |  | 0 of 59 | 59 |
| :indeterminate (`indeterminate`) | not measured |  | 0 of 6 | 6 |
| IndexedDB (`indexeddb`) | not measured |  | 427 of 818 | 818 |
| Individual transform properties (`individual-transforms`) | supported | 91% | 100% to 100% | 25 |
| inert (`inert`) | not measured |  | 0 of 29 | 29 |
| inherit (`inherit-value`) | own tests |  |  | 2 |
| initial (`initial-value`) | own tests |  |  | 2 |
|  (`input`) | not measured |  | 0 of 78 | 78 |
|  (`input-button`) | own tests |  |  | 2 |
|  (`input-checkbox`) | not measured |  | 0 of 24 | 24 |
| Date and time types (`input-date-time`) | not measured |  | 0 of 23 | 23 |
| Email, telephone, and URL types (`input-email-tel-url`) | not measured |  | 0 of 5 | 5 |
| input (event) (`input-event`) | own tests |  |  | 0 |
|  (`input-file`) | own tests |  |  | 4 |
|  (`input-file-multiple`) | own tests |  |  | 0 |
|  (`input-hidden`) | own tests |  |  | 2 |
|  (`input-image`) | own tests |  |  | 3 |
|  (`input-number`) | not measured |  | 0 of 8 | 8 |
|  (`input-password`) | own tests |  |  | 3 |
|  (`input-radio`) | not measured |  | 0 of 18 | 18 |
|  (`input-range`) | not measured |  | 0 of 18 | 18 |
|  (`input-reset`) | own tests |  |  | 1 |
| Input selectors (`input-selectors`) | not measured |  | 5 of 9 | 9 |
|  (`input-submit`) | own tests |  |  | 2 |
| inputmode (`inputmode`) | own tests |  |  | 0 |
|  (`ins`) | own tests |  |  | 1 |
| Interaction media queries (`interaction`) | own tests |  |  | 0 |
| Intersection observer (`intersection-observer`) | partial | 61% | 89% to 95% | 117 |
| Intl (`intl`) | own tests |  |  | 0 |
| Intl.DisplayNames (`intl-display-names`) | own tests |  |  | 0 |
| Intl.ListFormat (`intl-list-format`) | own tests |  |  | 0 |
| Intl.Locale (`intl-locale`) | own tests |  |  | 0 |
| Intl.PluralRules (`intl-plural-rules`) | own tests |  |  | 0 |
| Intl.RelativeTimeFormat (`intl-relative-time-format`) | own tests |  |  | 0 |
| Intl.Segmenter (`intl-segmenter`) | own tests |  |  | 0 |
| :is() (`is`) | supported | 90% | 93% to 99% | 14 |
| isSecureContext (`is-secure-context`) | not measured |  | 0 of 12 | 12 |
| isolation (`isolation`) | not measured |  | 1 of 5 | 5 |
| Iterators and the for...of loop (`iterators`) | own tests |  |  | 0 |
| JavaScript (initial core language support) (`javascript`) | own tests |  |  | 0 |
| JPEG (`jpeg`) | own tests |  |  | 0 |
| JavaScript modules (`js-modules`) | not measured |  | 0 of 138 | 138 |
| JavaScript modules in workers (`js-modules-workers`) | partial | 59% | 93% to 95% | 16 |
| JSON (`json`) | own tests |  |  | 0 |
|  (`kbd`) | own tests |  |  | 0 |
| Keyboard events (`keyboard-events`) | not measured |  | 0 of 10 | 10 |
| Lab and LCH (`lab`) | supported | 100% | 100% to 100% | 20 |
|  (`label`) | not measured |  | 0 of 10 | 10 |
| :lang() (`lang`) | supported | 97% | 78% to 100% | 83 |
| lang (`lang-attr`) | not measured |  | 4 of 20 | 20 |
| Language (`language`) | own tests |  |  | 2 |
| Layout direction override (`layout-direction-override`) | missing | 46% | 93% to 99% | 206 |
| Let and const (`let-const`) | own tests |  |  | 0 |
| letter-spacing (`letter-spacing`) | partial | 82% | 96% to 98% | 93 |
| lh unit (`lh`) | partial | 55% | 100% to 100% | 9 |
| light-dark() (`light-dark`) | supported | 91% | 100% to 100% | 7 |
| line-break (`line-break`) | supported | 91% | 94% to 98% | 173 |
| line-height (`line-height`) | supported | 100% | 100% to 100% | 85 |
| linear() easing (`linear-easing`) | own tests |  |  | 3 |
|  (`link`) | not measured |  | 0 of 34 | 34 |
|  (`link-rel-preconnect`) | own tests |  |  | 2 |
|  (`link-rel-preload`) | not measured |  | 0 of 45 | 45 |
| Link selectors (`link-selectors`) | supported | 90% | 90% to 100% | 10 |
| , , and (`list-elements`) | not measured |  | 7 of 68 | 68 |
| List style (`list-style`) | missing | 46% | 79% to 100% | 92 |
| Lazy-loading images and iframes (`loading-lazy`) | not measured |  | 0 of 78 | 78 |
| localStorage and sessionStorage (`localstorage`) | not measured |  | 0 of 57 | 57 |
| Location (`location`) | not measured |  | 0 of 58 | 58 |
| Logical assignments (`logical-assignments`) | own tests |  |  | 0 |
| Logical properties (`logical-properties`) | not measured |  | 0 of 90 | 90 |
|  (`main`) | own tests |  |  | 0 |
| Map (initial support) (`map`) | own tests |  |  | 0 |
| margin (`margin`) | supported | 95% | 98% to 99% | 397 |
|  (`mark`) | own tests |  |  | 0 |
| mask-type (`mask-type`) | not measured |  | 3 of 6 | 6 |
| Masks (`masks`) | partial | 55% | 63% to 98% | 146 |
| matchMedia (`matchmedia`) | partial | 73% | 96% to 100% | 11 |
| MathML (`mathml`) | not measured |  | 6 of 490 | 490 |
| Media capabilities (`media-capabilities`) | not measured |  | 0 of 12 | 12 |
| Media playback quality (`media-playback-quality`) | own tests |  |  | 1 |
| Media queries (`media-queries`) | supported | 91% | 99% to 100% | 45 |
| Media query range syntax (`media-query-range-syntax`) | own tests |  |  | 3 |
|  (`menu`) | own tests |  |  | 0 |
| messageerror (`messageerror`) | own tests |  |  | 2 |
|  (`meta`) | not measured |  | 0 of 27 | 27 |
| Meta refresh (`meta-refresh`) | own tests |  |  | 0 |
|  (`meter`) | not measured |  | 0 of 8 | 8 |
| min(), max(), and clamp() (`min-max-clamp`) | supported | 98% | 99% to 100% | 34 |
| min-content and max-content (`min-max-content`) | partial | 55% | 68% to 100% | 45 |
| Min and max width and height (`min-max-width-height`) | partial | 83% | 100% to 100% | 6 |
| mix-blend-mode (`mix-blend-mode`) | partial | 58% | 81% to 98% | 55 |
| Mixed content handling (`mixed-content`) | not measured |  | 0 of 388 | 388 |
| :modal (`modal`) | own tests |  |  | 2 |
|  (`modulepreload`) | not measured |  | 0 of 14 | 14 |
| Motion path (`motion-path`) | not measured |  | 107 of 154 | 154 |
| Mouse events (`mouse-events`) | not measured |  | 4 of 43 | 43 |
| Multi-column layout (`multi-column`) | partial | 67% | 72% to 99% | 211 |
| MutationObserver (`mutationobserver`) | partial | 81% | 100% to 100% | 17 |
| Named colors (`named-color`) | own tests |  |  | 3 |
| @namespace (`namespace`) | not measured |  | 57 of 130 | 130 |
|  (`nav`) | own tests |  |  | 0 |
| Navigation timing performance entries (`navigation-timing`) | not measured |  | 0 of 60 | 60 |
| Navigator (`navigator`) | own tests |  |  | 0 |
| Nesting (`nesting`) | not measured |  | 28 of 45 | 45 |
| :not() (`not`) | partial | 89% | 91% to 100% | 11 |
| :nth-child() (`nth-child`) | supported | 100% | 100% to 100% | 6 |
| :nth-child() of (`nth-child-of`) | partial | 79% | 93% to 100% | 68 |
| :nth-of-type() pseudo-classes (`nth-of-type`) | supported | 100% | 100% to 100% | 16 |
| Nullish coalescing (`nullish-coalescing`) | own tests |  |  | 0 |
| Math and numbers (`number`) | own tests |  |  | 0 |
| Numeric separators (`numeric-separators`) | own tests |  |  | 0 |
|  (`object`) | not measured |  | 0 of 20 | 20 |
| object-fit (`object-fit`) | missing | 25% | 45% to 98% | 139 |
| Object.hasOwn() (`object-hasown`) | own tests |  |  | 0 |
| Object (`object-object`) | own tests |  |  | 0 |
| object-position (`object-position`) | not measured |  | 18 of 23 | 23 |
| Offscreen canvas (`offscreen-canvas`) | not measured |  | 532 of 1115 | 1115 |
| Oklab and OkLCh (`oklab`) | supported | 100% | 100% to 100% | 26 |
| Online status (`online`) | own tests |  |  | 3 |
| opacity (`opacity`) | partial | 81% | 94% to 98% | 17 |
| Opacity (SVG) (`opacity-svg`) | not measured |  | 0 of 9 | 9 |
| Optional catch binding (`optional-catch-binding`) | own tests |  |  | 0 |
| Origin private file system (`origin-private-file-system`) | not measured |  | 0 of 5 | 5 |
| outline (`outline`) | supported | 88% | 68% to 100% | 36 |
| Outlines (`outlines`) | not measured |  | 53 of 70 | 70 |
|  (`output`) | own tests |  |  | 2 |
| Overflow media queries (`overflow`) | own tests |  |  | 1 |
| overflow: clip (`overflow-clip`) | supported | 79% | 74% to 95% | 21 |
| overflow (`overflow-shorthand`) | partial | 67% | 78% to 100% | 49 |
| overflow-wrap (`overflow-wrap`) | partial | 86% | 94% to 100% | 59 |
|  (`p`) | own tests |  |  | 1 |
| padding (`padding`) | supported | 96% | 100% to 100% | 346 |
| Page breaks (`page-breaks`) | own tests |  |  | 0 |
| Page transition events (`page-transition-events`) | own tests |  |  | 0 |
| Page visibility (`page-visibility`) | not measured |  | 0 of 10 | 10 |
| paint-order (`paint-order`) | not measured |  | 0 of 9 | 9 |
| Paint timing performance entries (`paint-timing`) | not measured |  | 0 of 59 | 59 |
| Performance (`performance`) | not measured |  | 0 of 134 | 134 |
| Permissions (`permissions`) | not measured |  | 0 of 14 | 14 |
| Physical properties (`physical-properties`) | supported | 96% | 100% to 100% | 200 |
|  (`picture`) | own tests |  |  | 1 |
| ::placeholder (`placeholder`) | own tests |  |  | 4 |
| :placeholder-shown (`placeholder-shown`) | partial | 50% | 100% to 100% | 7 |
| PNG (`png`) | not measured |  | 0 of 65 | 65 |
| pointer-events (`pointer-events`) | own tests |  |  | 1 |
| Pointer Events (`pointer-events-api`) | not measured |  | 0 of 207 | 207 |
| Position (`position`) | own tests |  |  | 4 |
| postMessage (`postmessage`) | not measured |  | 91 of 121 | 121 |
|  (`pre`) | own tests |  |  | 3 |
| prefers-color-scheme media query (`prefers-color-scheme`) | supported | 67% | 67% to 100% | 6 |
| prefers-contrast media query (`prefers-contrast`) | own tests |  |  | 1 |
| prefers-reduced-motion media query (`prefers-reduced-motion`) | own tests |  |  | 1 |
| Preloading responsive images (`preloading-responsive-images`) | own tests |  |  | 2 |
| preservesPitch (`preserves-pitch`) | own tests |  |  | 1 |
| window.print() (`print`) | own tests |  |  | 3 |
| Print events (`print-events`) | own tests |  |  | 0 |
|  (`progress`) | not measured |  | 0 of 6 | 6 |
| Promise (initial support) (`promise`) | own tests |  |  | 0 |
| Promise.allSettled() (`promise-allsettled`) | own tests |  |  | 0 |
| Promise.any() (`promise-any`) | own tests |  |  | 0 |
| Promise finally() (`promise-finally`) | own tests |  |  | 0 |
| Promise.withResolvers() (`promise-withresolvers`) | own tests |  |  | 0 |
| Proxy and Reflect (`proxy-reflect`) | own tests |  |  | 0 |
|  (`q`) | own tests |  |  | 0 |
| Q unit (`q-unit`) | own tests |  |  | 2 |
| queueMicrotask() (`queuemicrotask`) | not measured |  | 0 of 10 | 10 |
| Quotes (`quotes`) | missing | 22% | 69% to 91% | 45 |
| :read-only and :read-write (`read-write-pseudos`) | own tests |  |  | 4 |
| rect() and xywh() (`rect-xywh`) | not measured |  | 0 of 6 | 6 |
| Referrer policy (`referrer-policy`) | not measured |  | 0 of 1432 | 1432 |
| Regular expressions (`regexp`) | own tests |  |  | 0 |
| Relative positioning (`relative-positioning`) | partial | 70% | 79% to 99% | 77 |
| rem (`rem`) | own tests |  |  | 2 |
| requestAnimationFrame() (`request-animation-frame`) | not measured |  | 0 of 12 | 12 |
| requestAnimationFrame() in workers (`request-animation-frame-workers`) | own tests |  |  | 1 |
| Resize observer (`resize-observer`) | partial | 70% | 84% to 96% | 40 |
| resolution media query (`resolution`) | own tests |  |  | 0 |
| resolution media query (compatibility prefixes) (`resolution-compat`) | own tests |  |  | 0 |
| Resource size (`resource-size`) | own tests |  |  | 2 |
| Resource timing performance entries (`resource-timing`) | not measured |  | 0 of 134 | 134 |
| revert (`revert-value`) | missing | 41% | 64% to 100% | 11 |
| RGB (`rgb`) | supported | 100% | 100% to 100% | 24 |
| rlh unit (`rlh`) | own tests |  |  | 3 |
| :root (`root`) | own tests |  |  | 4 |
| round(), mod(), and rem() (`round-mod-rem`) | own tests |  |  | 4 |
|  (`ruby`) | own tests |  |  | 1 |
|  (`s`) | own tests |  |  | 0 |
| Safe area inset environment variables (`safe-area-inset`) | own tests |  |  | 1 |
|  (`samp`) | own tests |  |  | 0 |
| :scope (pseudo-class) (`scope-pseudo`) | own tests |  |  | 3 |
| Screen (`screen`) | supported | 100% | 100% to 100% | 6 |
| Screen orientation (`screen-orientation`) | not measured |  | 0 of 6 | 6 |
| and (`script`) | not measured |  | 0 of 299 | 299 |
| scripting media query (`scripting`) | own tests |  |  | 3 |
| scroll-behavior (`scroll-behavior`) | partial | 69% | 98% to 100% | 14 |
| Scroll methods on elements (`scroll-elements`) | partial | 86% | 91% to 100% | 27 |
| scrollIntoView() (`scroll-into-view`) | partial | 65% | 94% to 95% | 31 |
| Scroll snap (`scroll-snap`) | not measured |  | 0 of 173 | 173 |
|  (`search`) | own tests |  |  | 2 |
|  (`search-input-type`) | own tests |  |  | 1 |
|  (`section`) | own tests |  |  | 0 |
|  (`select`) | not measured |  | 0 of 93 | 93 |
| Selection (`selection-api`) | not measured |  | 0 of 154 | 154 |
| Selectors (core) (`selectors`) | not measured |  | 208 of 274 | 274 |
| Server-sent events (`server-sent-events`) | supported | 98% | 96% to 100% | 111 |
| Server timing (`server-timing`) | not measured |  | 0 of 10 | 10 |
| Set (initial support) (`set`) | own tests |  |  | 0 |
| Set methods (`set-methods`) | own tests |  |  | 0 |
| setInterval (`setinterval`) | not measured |  | 5 of 14 | 14 |
| setTimeout() (`settimeout`) | not measured |  | 4 of 11 | 11 |
| Shadow DOM (`shadow-dom`) | not measured |  | 0 of 139 | 139 |
| Shadow parts (`shadow-parts`) | not measured |  | 5 of 54 | 54 |
| shape-outside (`shape-outside`) | not measured |  | 238 of 355 | 355 |
| shapes (`shapes`) | not measured |  | 1 of 15 | 15 |
|  (`slot`) | not measured |  | 2 of 40 | 40 |
| Imperative slot assignment (`slot-assign`) | not measured |  | 0 of 8 | 8 |
|  (`small`) | own tests |  |  | 0 |
| SMIL SVG animations (`smil-svg-animations`) | not measured |  | 0 of 294 | 294 |
|  (`source`) | supported | 94% | 60% to 94% | 19 |
| Sourcemap header (`sourcemap-header`) | own tests |  |  | 0 |
|  (`span`) | own tests |  |  | 0 |
| spellcheck (`spellcheck`) | not measured |  | 0 of 13 | 13 |
| Spread syntax (`spread`) | own tests |  |  | 0 |
| srcset and sizes (`srcset`) | not measured |  | 0 of 19 | 19 |
| Stable array sort (`stable-array-sort`) | own tests |  |  | 0 |
| :state() (`state`) | not measured |  | 2 of 9 | 9 |
| Static positioning (`static-positioning`) | own tests |  |  | 2 |
| steps() easing (`steps-easing`) | not measured |  | 8 of 14 | 14 |
| Sticky positioning (`sticky-positioning`) | partial | 76% | 88% to 100% | 105 |
| Storage access (`storage-access`) | not measured |  | 0 of 24 | 24 |
| Storage manager (`storage-manager`) | not measured |  | 0 of 21 | 21 |
| Streams (`streams`) | not measured |  | 0 of 217 | 217 |
| String at() (`string-at`) | own tests |  |  | 0 |
| String codePointAt() and fromCodePoint() (`string-codepoint`) | own tests |  |  | 0 |
| String includes() (`string-includes`) | own tests |  |  | 0 |
| String matchAll() (`string-matchall`) | own tests |  |  | 0 |
| String normalize() (`string-normalize`) | own tests |  |  | 0 |
| String padStart() and padEnd() (`string-pad`) | own tests |  |  | 0 |
| String raw() (`string-raw`) | own tests |  |  | 0 |
| String repeat() (`string-repeat`) | own tests |  |  | 0 |
| String replaceAll() (`string-replaceall`) | own tests |  |  | 0 |
| String startsWith() and endsWith() (`string-startsends-with`) | own tests |  |  | 0 |
| String trimStart() and trimEnd() (`string-trim-startend`) | own tests |  |  | 0 |
| String isWellFormed() and toWellFormed() (`string-wellformed`) | own tests |  |  | 0 |
| String (initial support) (`strings`) | own tests |  |  | 0 |
|  (`strong`) | own tests |  |  | 1 |
| structuredClone() (`structured-clone`) | own tests |  |  | 3 |
|  (`style`) | not measured |  | 0 of 31 | 31 |
| style (attribute) (`style-attr`) | not measured |  | 0 of 17 | 17 |
| and (`sub-sup`) | own tests |  |  | 0 |
| Subgrid (`subgrid`) | partial | 63% | 87% to 97% | 128 |
| Subresource integrity (`subresource-integrity`) | own tests |  |  | 0 |
| @supports (`supports`) | supported | 90% | 96% to 99% | 126 |
| @supports (compatibility prefix) (`supports-compat`) | own tests |  |  | 1 |
| SVG (`svg`) | not measured |  | 12 of 145 | 145 |
| SVG filters (`svg-filters`) | not measured |  | 0 of 6 | 6 |
| Symbol (`symbol`) | own tests |  |  | 0 |
| System colors (`system-color`) | supported | 91% | 48% to 100% | 29 |
| tab-size (`tab-size`) | missing | 40% | 77% to 100% | 22 |
| tabindex (`tabindex`) | not measured |  | 0 of 8 | 8 |
| Tables (`table`) | not measured |  | 0 of 32 | 32 |
| :target (`target`) | not measured |  | 5 of 9 | 9 |
|  (`template`) | not measured |  | 19 of 43 | 43 |
| Template literals (`template-literals`) | own tests |  |  | 0 |
| text-align (`text-align`) | partial | 83% | 84% to 100% | 66 |
| text-align-last (`text-align-last`) | supported | 92% | 99% to 100% | 37 |
| text-combine-upright (`text-combine-upright`) | partial | 48% | 55% to 94% | 37 |
| text-decoration (`text-decoration`) | partial | 65% | 86% to 95% | 177 |
| text-decoration-skip-ink (`text-decoration-skip-ink`) | own tests |  |  | 0 |
| text-emphasis (`text-emphasis`) | missing | 6% | 15% to 99% | 132 |
| Text encoding and decoding (`text-encoding`) | not measured |  | 0 of 1348 | 1348 |
| text-indent (`text-indent`) | partial | 73% | 88% to 96% | 26 |
| text-orientation (`text-orientation`) | not measured |  | 13 of 21 | 21 |
| Text overflow (`text-overflow`) | missing | 34% | 68% to 86% | 98 |
| text-shadow (`text-shadow`) | supported | 72% | 69% to 94% | 42 |
| Text stroke and fill (compatibility prefixes) (`text-stroke-fill`) | not measured |  | 3 of 12 | 12 |
| Text tracks (`text-tracks`) | supported | 91% | 92% to 99% | 105 |
| text-transform (`text-transform`) | partial | 65% | 88% to 93% | 164 |
| text-underline-offset (`text-underline-offset`) | not measured |  | 14 of 19 | 19 |
| text-underline-position (`text-underline-position`) | not measured |  | 8 of 11 | 11 |
| text-wrap: balance (`text-wrap-balance`) | missing | 39% | 75% to 93% | 28 |
|  (`textarea`) | not measured |  | 0 of 27 | 27 |
|  (`textpath`) | own tests |  |  | 0 |
|  (`time`) | own tests |  |  | 1 |
|  (`title`) | not measured |  | 0 of 15 | 15 |
| title (attribute) (`title-attr`) | own tests |  |  | 0 |
| touch-action (`touch-action`) | not measured |  | 0 of 36 | 36 |
| Transferable ArrayBuffer (`transferable-arraybuffer`) | own tests |  |  | 0 |
| transform-box (`transform-box`) | partial | 65% | 88% to 100% | 34 |
| 2D transforms (`transforms2d`) | supported | 91% | 98% to 100% | 654 |
| 3D transforms (`transforms3d`) | partial | 81% | 96% to 98% | 188 |
| Transitions (CSS) (`transitions`) | partial | 82% | 96% to 98% | 94 |
| translate (`translate`) | not measured |  | 0 of 8 | 8 |
| Trigonometric functions (CSS) (`trig-functions`) | supported | 100% | 100% to 100% | 6 |
| Two-value display property (`two-value-display`) | partial | 47% | 50% to 65% | 5 |
| Typed array iteration methods (`typed-array-iteration-methods`) | own tests |  |  | 0 |
| Typed array iterators (`typed-array-iterators`) | own tests |  |  | 0 |
| Typed arrays (initial support) (`typed-arrays`) | own tests |  |  | 0 |
|  (`u`) | own tests |  |  | 0 |
| Unicode point escapes (`unicode-point-escapes`) | own tests |  |  | 0 |
| unset (`unset-value`) | supported | 100% | 100% to 100% | 12 |
| Update frequency media query (`update`) | own tests |  |  | 1 |
| Upgrade insecure requests (`upgrade-insecure-requests`) | not measured |  | 0 of 180 | 180 |
| URL (`url`) | not measured |  | 0 of 77 | 77 |
| URL.canParse() (`url-canparse`) | own tests |  |  | 2 |
| User action pseudo-classes (`user-action-pseudos`) | own tests |  |  | 3 |
| User activation (`user-activation`) | not measured |  | 0 of 60 | 60 |
| User agent sniffing (`user-agent-sniffing`) | own tests |  |  | 4 |
| :user-valid and :user-invalid (`user-pseudos`) | own tests |  |  | 3 |
|  (`var`) | own tests |  |  | 0 |
| vertical-align (`vertical-align`) | supported | 94% | 93% to 100% | 88 |
|  (`video`) | not measured |  | 2 of 43 | 43 |
| Small, large, and dynamic viewport units (`viewport-unit-variants`) | supported | 100% | 100% to 100% | 7 |
| Viewport units (`viewport-units`) | supported | 97% | 64% to 100% | 39 |
| visibility (`visibility`) | supported | 100% | 100% to 100% | 7 |
| Visual viewport API (`visual-viewport`) | not measured |  | 0 of 21 | 21 |
|  (`wbr`) | own tests |  |  | 1 |
| Weak references (`weak-references`) | own tests |  |  | 0 |
| WeakMap (`weakmap`) | own tests |  |  | 0 |
| WeakSet (`weakset`) | own tests |  |  | 0 |
| Web animations (`web-animations`) | partial | 76% | 91% to 94% | 155 |
| Web Cryptography (`web-cryptography`) | not measured |  | 0 of 287 | 287 |
| Locks (`web-locks`) | not measured |  | 0 of 76 | 76 |
| WebP (`webp`) | own tests |  |  | 0 |
| WebSockets (`websockets`) | supported | 90% | 94% to 98% | 555 |
| WebVTT (`webvtt`) | not measured |  | 39 of 143 | 143 |
| WebVTT cue settings (`webvtt-cue-settings`) | supported | 100% | 100% to 100% | 6 |
| :where() (`where`) | own tests |  |  | 3 |
| white-space (`white-space`) | partial | 74% | 80% to 92% | 503 |
| white-space-collapse (`white-space-collapse`) | partial | 78% | 90% to 98% | 8 |
| Width and height (`width-height`) | partial | 88% | 98% to 100% | 759 |
| will-change (`will-change`) | partial | 72% | 94% to 100% | 52 |
| Window (`window`) | not measured |  | 0 of 89 | 89 |
| word-break (`word-break`) | partial | 74% | 88% to 92% | 74 |
| word-spacing (`word-spacing`) | supported | 93% | 98% to 100% | 84 |
| writing-mode (`writing-mode`) | missing | 49% | 95% to 99% | 1193 |
| X-Frame-Options (`x-frame-options`) | own tests |  |  | 0 |
| XMLHttpRequest (`xhr`) | not measured |  | 0 of 444 | 444 |
| XMLSerializer (`xml-serializer`) | own tests |  |  | 2 |
| XPath (`xpath`) | not measured |  | 0 of 29 | 29 |
| z-index (`z-index`) | supported | 100% | 100% to 100% | 39 |
| zoom (`zoom`) | not measured |  | 0 of 144 | 144 |
