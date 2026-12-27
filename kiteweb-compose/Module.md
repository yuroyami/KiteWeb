# Module kiteweb-compose

The view of KiteWeb for Compose Multiplatform. It draws the pictures that a page sends, scrolls and zooms on the UI
thread, brings fingers, mice, wheels and keys to the page, and asks the person what a page wants to know.

A screen reader finds one light node for each thing of the page that can be read or used near the visible part, with the role
and the name that HTML and ARIA give it, and it can click, type, move sliders and scroll. Links are links, headings are
headings, and live regions speak when they change. On Android and iOS this work begins when a service such as TalkBack or
VoiceOver runs. Other platforms do not tell, so it is always on there and rests when the page does.

The text of a page follows the text size that the person has chosen for the phone, which `KiteWebViewOptions.scalesText`
turns off. A field that has the focus stays above the keyboard, boxes with `scroll-snap-type` stop where they should, and
dialogs and popovers of a page lie above all of it. When an element of the page asks for the whole screen after a tap, such as
a video, the page moves into a window of its own with all that it holds, and the back gesture brings it back.
`KiteWebViewOptions.fullscreen` replaces that window.
