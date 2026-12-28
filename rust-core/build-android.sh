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

ABIS_RAW="${ANDROID_ABIS:-armeabi-v7a arm64-v8a x86 x86_64}"
read -r -a ABIS <<< "${ABIS_RAW//,/ }"
TARGET_ARGS=()
for abi in "${ABIS[@]}"; do
  TARGET_ARGS+=(-t "${abi}")
done

BINDGEN_ABI="${ABIS[0]}"
for abi in "${ABIS[@]}"; do
  if [[ "${abi}" == "arm64-v8a" ]]; then
    BINDGEN_ABI="arm64-v8a"
    break
  fi
done

cargo ndk \
  "${TARGET_ARGS[@]}" \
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
  "${JNI_OUT}/${BINDGEN_ABI}/librorayomi_download_engine.so"

echo "Generated UniFFI bindings:"
find "${KT_OUT}" -type f | sort
