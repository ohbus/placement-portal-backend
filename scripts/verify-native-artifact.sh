#!/usr/bin/env bash
set -euo pipefail

service="${1:?service name is required}"
artifact="${2:?native artifact path is required}"
expected_arch="${3:-}"
test -x "$artifact"
file_output=$(file -b "$artifact")
if [[ "$file_output" != *"executable"* || "$file_output" == *"shared library"* || "$file_output" == *"dynamically linked shared library"* ]]; then
  echo "native artifact is not an executable: $service ($file_output)" >&2
  exit 1
fi
if [[ -n "$expected_arch" ]]; then
  case "$expected_arch" in
    amd64) [[ "$file_output" == *"x86-64"* ]] || { echo "native artifact architecture mismatch: expected amd64 ($file_output)" >&2; exit 1; } ;;
    arm64) [[ "$file_output" == *"arm64"* || "$file_output" == *"aarch64"* ]] || { echo "native artifact architecture mismatch: expected arm64 ($file_output)" >&2; exit 1; } ;;
    *) echo "unsupported expected architecture: $expected_arch" >&2; exit 2 ;;
  esac
fi
echo "native executable verified: $service ($artifact)"
