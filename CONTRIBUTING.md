# Contributing to KiteWeb

KiteWeb is a web view for Kotlin Multiplatform with its own engine. This file holds the rules for a change and the commands to run before a commit.

## The gate

Every change must pass these commands:

```sh
./kotlin build -p jvm
./kotlin test -p jvm
./kotlin check abi
```

A Kotlin/Native build starts one compiler process for each target, and each process can use 3 GB of memory. Build only the platforms that your change touches, one module and one platform for each call:

```sh
./kotlin task :<module>:compileMacosArm64Release
```

## The script engine

`build-plugins/cage` builds the C code in `kiteweb-script/native` with [zig](https://ziglang.org), and downloads zig
once if the variable `ZIG` does not name one. The first build takes a few minutes. zig writes the libraries for every
platform on any computer, but the bindings of Kotlin/Native for Apple need a Mac.

## The web interfaces

`kiteweb-engine/embed/interfaces.txt` holds the interfaces of the web as data. `tools/generate_interfaces.mjs` writes it
from the standards. A person writes only what a member does, in Kotlin (`*Bindings.kt`) or in the two scripts beside the
data. A member without behaviour does not exist for a page, so a page can detect that it is missing.

`tools/generate_messages.py` writes the messages of `kiteweb-protocol` from `messages.txt`.

## Web Platform Tests

The tests need a checkout of [wpt](https://github.com/web-platform-tests/wpt). The run writes `wpt/results`:

```sh
KITEWEB_WPT=/path/to/wpt KITEWEB_WPT_FOLDERS="dom html/syntax" ./kotlin test -p jvm -m kiteweb-engine --include-classes='*WptTest'
```

`wpt/run.sh` does the same with less to type, and also runs the tests through the network and those that compare pictures. `tools/chrome_wpt.cjs` tells what Chrome says to the same tests.

## Public API

Every module uses the explicit API mode of Kotlin, so each public declaration states its visibility and its type.

The committed dumps in `<module>/api` record the public API. `./kotlin check abi` fails when the code and the JVM dump differ.

1. Change the public declaration.
2. Run `./kotlin do updateAbi`.
3. Commit the changed dump with the code.

The klib dump covers the native and web platforms. Compile each platform first, then run `./kotlin do updateKlibAbi` and `./kotlin check klibAbi`.

## Versions

- Kotlin: `settings.kotlin.version` in `library.module-template.yaml` and in each `build-plugins/*/module.yaml`.
- Kotlin Toolchain: `kotlin_cli_version` in the `kotlin` script. Change it with `./kotlin update`.
- Libraries: `libs.versions.toml`.

## Commits

- Write the commit message in lower case.
- A commit that solves an issue ends with a `Closes #N` line, one line for each issue.
- Work on `main`.

## Plans

Plans, audits and task lists live in the [issues](https://github.com/yuroyami/KiteWeb/issues), not in files.
