#!/usr/bin/env bash
# Writes a stub game/code/table crate when the real generated game code is absent, so the
# Android shell and APK can be built in CI. A real build with `sb4 recompile` output uses the
# generated crate and never runs this stub.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
table="$root/game/code/table"

if [ -f "$table/Cargo.toml" ] && [ -f "$table/src/lib.rs" ]; then
    echo "game/code/table exists; using the generated game code"
    exit 0
fi

echo "game/code/table is missing; writing a stub so the Android shell can build"
mkdir -p "$table/src"
cat > "$table/Cargo.toml" <<'EOF'
[package]
name = "sb4-code"
version = "0.1.0"
edition = "2024"

[lib]
doctest = false
test = false

[dependencies]
sb4-runtime = { path = "../../../crates/runtime" }
EOF
cat > "$table/src/lib.rs" <<'EOF'
//! Stub written by scripts/android-stub-code.sh when the real game code is absent.
//! The APK builds and installs, but the game cannot start until `sb4 recompile` writes the real
//! code into game/code/table.

use sb4_runtime::GuestFn;

/// Guest address of the program entry point (none in the stub).
pub const ENTRY_POINT: u32 = 0;

/// Every recompiled function with its guest address (none in the stub).
pub static FUNCTIONS: [(u32, GuestFn); 0] = [];
EOF
