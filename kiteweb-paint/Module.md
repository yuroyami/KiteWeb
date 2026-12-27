# Module kiteweb-paint

Turns the boxes of a page into a display list: a flat list of drawing commands with the spaces, clips and effects that they stand in.
The list never changes, so a view can replay it while the page works on the next one. The module also draws a list into a bitmap in plain
Kotlin, draws SVG, and tells which element lies under a point.
