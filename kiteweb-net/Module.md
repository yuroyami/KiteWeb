# Module kiteweb-net

`KtorLoader` brings pages, scripts and pictures from the network with Ktor. It follows no redirect and keeps no cookies
and no cache, because the host half of KiteWeb decides about those. On the JVM and Android it also refuses names of
foreign pages that lead to private addresses, after the lookup.
