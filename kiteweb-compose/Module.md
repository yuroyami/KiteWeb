# Module kiteweb-compose

The view of KiteWeb for Compose Multiplatform. It draws the pictures that a page sends, scrolls and zooms on the UI
thread, brings fingers, mice, wheels and keys to the page, and asks the person what a page wants to know.

A screen reader finds one light node for each thing of the page that can be read or used near the visible part, with the role
and the name that HTML and ARIA give it, and it can click, type, move sliders and scroll. Links are links, headings are
headings, and live regions speak when they change. On Android and iOS this work begins when a service such as TalkBack or
VoiceOver runs. Other platforms do not tell, so it is always on there and rests when the page does.
