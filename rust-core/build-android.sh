#!/usr/bin/env bash
# SY-specific file
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
JNI_OUT="${REPO_ROOT}/core/download-rs/src/main/jniLibs"
KT_OUT="${REPO_ROOT}/core/download-rs/build/generated/uniffi/kotlin"
MIN_API=26

mkdir -p "${JNI_OUT}" "${KT_OUT}"
cd "${SCRIPT_DIR}"

cargo ndk \
  -t armeabi-v7a \
  -t arm64-v8a \
  -t x86 \
  -t x86_64 \
  --platform "${MIN_API}" \
  -o "${JNI_OUT}" \
  build --release -p rorayomi-download-ffi

cargo run \
  --release \
  -p rorayomi-download-ffi \
  --features bindgen-cli \
  --bin uniffi-bindgen \
  -- generate \
  --language kotlin \
  --no-format \
  --crate rorayomi_download_engine \
  --config "${SCRIPT_DIR}/crates/ffi/uniffi.toml" \
  --out-dir "${KT_OUT}" \
  "${JNI_OUT}/arm64-v8a/librorayomi_download_engine.so"

echo "Generated UniFFI bindings:"
find "${KT_OUT}" -type f | sort
