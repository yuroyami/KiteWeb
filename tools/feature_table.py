#!/usr/bin/env python3
"""Writes the feature table: which features of the web are supported, partial or missing.

    python3 tools/feature_table.py <web-features data.json> <checkout of the Web Platform Tests> <folder with browsers>

The folder holds `chrome.json`, `firefox.json` and `safari.json`, the summaries that https://wpt.fyi/api/runs names in
`results_url`. What KiteWeb passes comes from `wpt/results`. `wpt/features.txt` is the frozen list, and is only made
when it is not there. The table goes to `FEATURES.md`.
"""
import collections, fnmatch, json, os, re, subprocess, sys

ADD_ONS = {
    "WebGL": "webgl webgl-color-buffer-float webgl-compressed-texture-astc webgl-compressed-texture-etc webgl-compressed-texture-etc1 webgl-debug-renderer-info webgl-debug-shaders webgl-depth-texture webgl-lose-context webgl-oes-draw-buffers-indexed webgl2 angle-instanced-arrays ext-blend-minmax ext-color-buffer-float ext-color-buffer-half-float ext-shader-texture-lod ext-srgb ext-texture-filter-anisotropic oes-element-index-uint oes-fbo-render-mipmap oes-standard-derivatives oes-texture-float oes-texture-float-linear oes-texture-half-float oes-texture-half-float-linear oes-vertex-array-object",
    "WebAssembly": "wasm wasm-bigint wasm-bulk-memory wasm-exception-handling wasm-extended-constant-expressions wasm-multi-value wasm-mutable-globals wasm-non-trapping-float-to-int wasm-reference-types wasm-sign-extension-operators wasm-simd wasm-threads",
    "Web Audio": "web-audio audio-worklet offline-audio-context",
    "Camera and recording": "media-capture mediastream-recording capture-stream-canvas",
    "Service workers and push": "service-workers push notifications-apps",
    "Others": "speech-synthesis gamepad shared-memory pdf-viewer",
}
NOT_PLANNED = "webrtc webrtc-sctp webrtc-stats webauthn webauthn-public-key-easy encrypted-media-extensions credential-management"


def frozen_list(data, path):
    if os.path.exists(path):
        return [l.split("\t") for l in open(path, encoding="utf-8").read().splitlines() if l and l[0] != "#"]
    away = set(" ".join(ADD_ONS.values()).split()) | set(NOT_PLANNED.split())
    chosen = sorted(k for k, f in data.items() if f.get("kind") == "feature" and f["status"].get("baseline") == "high" and "discouraged" not in f and k not in away)
    clean = lambda s: re.sub(r"\s+", " ", re.sub(r"<[^>]+>|[|`]", "", s)).strip()
    with open(path, "w", encoding="utf-8") as o:
        o.write("# The features of version 1.0, frozen. Names from the web-features project (Apache License 2.0).\n")
        for k in chosen: o.write(f"{k}\t{clean(data[k]['name'])}\n")
    return [[k, clean(data[k]["name"])] for k in chosen]


def rules(checkout):
    """For each folder with a WEB_FEATURES.yml its rules in order. The first that fits a file counts."""
    git = lambda *a, **k: subprocess.run(["git", "-C", checkout, *a], capture_output=True, check=True, **k).stdout
    out = {}
    for path in [p for p in git("ls-tree", "-r", "HEAD", "--name-only").decode().splitlines() if p.endswith("/WEB_FEATURES.yml")]:
        text = git("show", "HEAD:" + path).decode(); found = []; name = None
        for line in text.splitlines():
            line = re.sub(r"\s+#.*$|^#.*$", "", line).rstrip()
            m = re.match(r"^\s*-\s+[\"']?([^\"'\[]+?)[\"']?:\s*(?:\[(.*)\])?$", line)
            if m: name = m[1]; found.append((name, [x.strip().strip("\"'") for x in (m[2] or "").split(",") if x.strip()])); continue
            m = re.match(r"^\s*(?:ids:\s*\[(.*)\]|-\s+([\w-]+))$", line)
            if m and found: found[-1][1].extend([x.strip() for x in m[1].split(",")] if m[1] is not None else [m[2]])
        out[os.path.dirname(path)] = found
    return out


def features_of(url, rules):
    path = url.split("?")[0].lstrip("/"); folder, name = os.path.split(path)
    names = {name, re.sub(r"\.any(\.[\w-]+)*\.html$", ".any.js", name), re.sub(r"\.window\.html$", ".window.js", name), re.sub(r"\.worker\.html$", ".worker.js", name)}
    # `x.https.any.worker.html` comes from `x.https.any.js`, and `x.window.html` from `x.window.js`.
    at = folder; inside = False
    while True:
        if at in rules:
            for pattern, ids in rules[at]:
                if pattern == "**": return ids
                if not inside and any(fnmatch.fnmatchcase(n, pattern) for n in names): return ids
            return []
        if not at: return []
        at = os.path.dirname(at); inside = True


def ours(folder):
    out = {}
    for f in sorted(os.listdir(folder)):
        for line in open(os.path.join(folder, f), encoding="utf-8"):
            m = re.match(r"^(ok|FAIL)\s+(\S+)", line)
            if m: out["/" + m[2]] = (int(m[1] == "ok"), 1); continue
            m = re.match(r"^([\w./-]+/\S+) (\d+)/(\d+)", line)
            if m: out["/" + m[1]] = (int(m[2]), int(m[3]))
    return out


def main():
    data = json.load(open(sys.argv[1], encoding="utf-8"))["features"]; root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    wanted = frozen_list(data, os.path.join(root, "wpt/features.txt"))
    where = rules(sys.argv[2]); mine = ours(os.path.join(root, "wpt/results")); browsers = {}
    for b in ("chrome", "firefox", "safari"): browsers[b] = json.load(open(os.path.join(sys.argv[3], b + ".json"), encoding="utf-8"))
    tests = collections.defaultdict(list); known = {k for k, _ in wanted}
    for url in browsers["chrome"]:
        if re.search(r"/crashtests/|-crash\.|\.tentative|-manual\.|/webdriver/|wpt_flags=|\.py(\?|$)", url) or not all(url in b for b in browsers.values()): continue
        for i in features_of(url, where):
            if i in known: tests[i].append(url)
    def share(r, url, total):
        if r is None: return 0.0
        passed, all_ = r
        return passed / max(total, all_, 1)
    rows = []; counts = collections.Counter(); todo = collections.Counter()
    for key, name in wanted:
        urls = []
        for u in tests[key]:
            rs = {b: browsers[b][u] for b in browsers}
            total = max(r["c"][1] for r in rs.values())
            # A reference test has no parts, so its state counts.
            of = {b: ((1.0 if r["s"] == "P" else 0.0) if r["c"][1] == 0 else r["c"][0] / max(total, 1)) for b, r in rs.items()}
            if any(of.values()): urls.append((u, total, of))
        measured = [(u, t, of) for u, t, of in urls if u in mine]
        for u, _, _ in urls:
            if u not in mine: todo["/".join(u.split("/")[1:3])] += 1
        if len(urls) < 5: state = "own tests"; line = ("", "")
        elif len(measured) < max(5, len(urls) * 0.8): state = "not measured"; line = ("", f"{len(measured)} of {len(urls)}")
        else:
            our = sum(share(mine[u], u, t) for u, t, _ in measured) / len(measured)
            their = [sum(of[b] for _, _, of in measured) / len(measured) for b in browsers]; best = max(their)
            state = "supported" if our >= best * 0.5 and (our >= min(their) or our >= best * 0.9) else "partial" if our >= best * 0.5 else "missing"
            line = (f"{our:.0%}", f"{min(their):.0%} to {best:.0%}")
        counts[state] += 1; rows.append((key, name, state, *line, len(urls)))
    with open(os.path.join(root, "FEATURES.md"), "w", encoding="utf-8") as o:
        o.write("# Features\n\nThis table is written by `tools/feature_table.py` from the results in `wpt/results`. Do not change it by hand.\n\n")
        o.write("*Supported* means at least as good as the weakest of Chrome, Firefox and Safari in the public tests of the feature. 90% of the best browser is always enough, and less than half never is. *Partial* means at least half of the best browser, and less is *missing*. *Own tests* are features with fewer than five public tests. *Not measured* means that fewer than four of five public tests ran.\n\n")
        o.write("| State | Features |\n|---|---|\n")
        for s in ("supported", "partial", "missing", "not measured", "own tests"): o.write(f"| {s} | {counts[s]} |\n")
        o.write(f"| all | {len(rows)} |\n\n| Feature | State | KiteWeb | Browsers | Public tests |\n|---|---|---|---|---|\n")
        for key, name, state, a, b, n in rows: o.write(f"| {name} (`{key}`) | {state} | {a} | {b} | {n} |\n")
    print(dict(counts)); print("Folders with tests that did not run:", todo.most_common(60))


main()
