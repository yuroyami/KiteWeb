# Module kiteweb-protocol

The messages between the two halves of KiteWeb. The page half runs the tree, scripts, styles and layout of one page.
The host half belongs to the app and has the network, the storage and the screen. Each message has a form in bytes, so
the halves can run in one process or in two.
