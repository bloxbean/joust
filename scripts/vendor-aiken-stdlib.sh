#!/usr/bin/env bash
# Vendors aiken-lang/stdlib into julc-state-aiken (ADR-0026 D5) from the tag's git tree, and records its tree hash:
#
#   scripts/vendor-aiken-stdlib.sh [version]          (default: v3.0.0)
#   scripts/vendor-aiken-stdlib.sh --check [version]  (re-fetches and compares with what is vendored; writes nothing)
#
# Copies aiken.toml, LICENSE, README.md and lib/** of the tag into julc-state-aiken/src/main/aiken-stdlib/<version>/
# and writes julc-state-aiken/src/main/aiken-stdlib/STDLIB.sha256 (the version, the tag's commit, the tree hash).
#
# The tree hash is SHA-256 over the lines "<path>\t<sha256 of the file>\n", one per vendored file, sorted by path
# (byte order), paths relative to the version directory with '/' separators. A GitHub tarball is not byte-stable; the
# tree hash is. org.julclang.state.aiken.AikenResources computes the same hash, and AikenPins holds the expected one:
# moving the stdlib means re-running this script and updating AikenPins (every Aiken-backed script hash moves).
# Needs git, shasum (or sha256sum).
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
check=false
if [[ "${1:-}" == "--check" ]]; then check=true; shift; fi
version="${1:-v3.0.0}"
base="$here/julc-state-aiken/src/main/aiken-stdlib"

if command -v sha256sum >/dev/null 2>&1; then sha() { sha256sum "$1" | cut -d' ' -f1; }
else sha() { shasum -a 256 "$1" | cut -d' ' -f1; }; fi

# tree_hash <dir>: the tree hash of every file under <dir>. A symbolic link (or anything but files and directories) is
# refused, as AikenResources.readDir and the resource bundling refuse it: what is hashed is what the compiler reads.
tree_hash() {
    odd="$(find "$1" ! -type f ! -type d)"
    if [ -n "$odd" ]; then
        echo "vendor-aiken-stdlib: not a regular file or directory (symbolic links are refused): $odd" >&2
        exit 1
    fi
    (cd "$1" && find . -type f | sed 's|^\./||' | LC_ALL=C sort | while IFS= read -r p; do
        printf '%s\t%s\n' "$p" "$(sha "$p")"
    done) | {
        if command -v sha256sum >/dev/null 2>&1; then sha256sum; else shasum -a 256; fi
    } | cut -d' ' -f1
}

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
git clone -q --depth 1 --branch "$version" https://github.com/aiken-lang/stdlib "$work/src" 2>/dev/null
commit="$(git -C "$work/src" rev-parse HEAD)"
mkdir -p "$work/out"
cp "$work/src/aiken.toml" "$work/src/LICENSE" "$work/src/README.md" "$work/out/"
cp -R "$work/src/lib" "$work/out/lib"
hash="$(tree_hash "$work/out")"

record="version=$version
commit=$commit
treeHash=$hash"

if $check; then
    [[ -d "$base/$version" ]] || { echo "not vendored: $base/$version" >&2; exit 1; }
    vendored="$(tree_hash "$base/$version")"
    [[ "$vendored" == "$hash" ]] || { echo "vendored tree $vendored differs from the tag's $hash" >&2; exit 1; }
    [[ "$(cat "$base/STDLIB.sha256")" == "$record" ]] || { echo "$base/STDLIB.sha256 is stale" >&2; exit 1; }
    echo "aiken-lang/stdlib $version ($commit): vendored tree matches, $hash"
    exit 0
fi

rm -rf "${base:?}/$version"
mkdir -p "$base"
cp -R "$work/out" "$base/$version"
printf '%s\n' "$record" > "$base/STDLIB.sha256"
echo "vendored aiken-lang/stdlib $version ($commit) into $base/$version"
echo "tree hash $hash: set AikenPins.STDLIB_TREE_HASH and STDLIB_COMMIT to these values"
