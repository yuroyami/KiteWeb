# Module kiteweb-script

The script engine of KiteWeb: QuickJS-ng inside a block of memory that it cannot leave.

`build-plugins/cage` compiles `native/engine.c` to WebAssembly and translates the result back to C, in which each
address is cut to the size of the block. `ScriptEngine` is the only way in, and `ScriptHost` the only way out.
Most apps never use this module directly: `kiteweb` brings it along.
