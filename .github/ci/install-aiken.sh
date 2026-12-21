#!/usr/bin/env bash
# The pinned Aiken compiler (AikenPins.COMPILER_NPM) for the jobs of .github/workflows/build.yml that build Aiken
# validators: installs @aiken-lang/aiken@1.1.23 under $RUNNER_TEMP/aiken and appends AIKEN_BIN=<binary> to
# $GITHUB_ENV. Its install script fetches the binary: it alone is rebuilt by name, as tree-sitter-cli is in the build
# job. The binary's digest is printed, not pinned (ADR-0026 §2): the build record of every Aiken build records it.
set -euo pipefail

prefix="${RUNNER_TEMP:-/tmp}/aiken"
mkdir -p "$prefix"
npm install --ignore-scripts --no-save --no-package-lock --no-audit --no-fund --prefix "$prefix" @aiken-lang/aiken@1.1.23
npm rebuild --prefix "$prefix" @aiken-lang/aiken
bin="$prefix/node_modules/@aiken-lang/aiken/node_modules/.bin_real/aiken"
test -x "$bin"
"$bin" --version
sha256sum "$bin"
echo "AIKEN_BIN=$bin" >> "$GITHUB_ENV"
