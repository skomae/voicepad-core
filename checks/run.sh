#!/bin/bash
# Builds the library, generates the bindings, and runs the same fixtures through
# Rust, Python, Swift and Kotlin. Needs macOS, cargo, swiftc and JAVA_HOME (17).
# Also C# when uniffi-bindgen-cs and dotnet are on the PATH.
#
# Every case in fixtures/*.json names its rule, so each checker dispatches on it and
# every rule is covered by one run.
set -euo pipefail
cd "$(dirname "$0")/.."
cargo test --quiet -p voicepad-core
cargo build --quiet --release -p voicepad-core
lib=target/release/libvoicepad_core.dylib
# Generated from the unstripped debug build: the bindings are read from its symbols.
cargo build --quiet -p voicepad-core
rm -rf generated
for lang in python swift kotlin; do
  cargo run --quiet -p voicepad-bindgen -- generate --no-format \
    --language "$lang" --out-dir "generated/$lang" target/debug/libvoicepad_core.dylib
done

fixtures=(fixtures/*.json)
# Gradle runs the checker from checks/kotlin, so it gets absolute paths.
absolute=()
for f in "${fixtures[@]}"; do absolute+=("$PWD/$f"); done

cp "$lib" generated/python/
python3 checks/check.py generated/python "${fixtures[@]}"

swiftc -o target/check-swift checks/main.swift generated/swift/voicepad_core.swift \
  -Xcc -fmodule-map-file=generated/swift/voicepad_coreFFI.modulemap \
  -I generated/swift target/release/libvoicepad_core.a
target/check-swift "${fixtures[@]}"

checks/kotlin/gradlew -p checks/kotlin -q run --args="${absolute[*]}"

if command -v uniffi-bindgen-cs >/dev/null && command -v dotnet >/dev/null; then
  uniffi-bindgen-cs --library --no-format --out-dir generated/csharp target/debug/libvoicepad_core.dylib
  dotnet run --project checks/csharp -- "${absolute[@]}"
else
  echo "C#: skipped (needs uniffi-bindgen-cs and dotnet on the PATH)"
fi
