#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

resolve_jdk17() {
  if [[ -n "${JAVA_HOME:-}" && -x "${JAVA_HOME}/bin/java" ]]; then
    local ver
    ver="$("${JAVA_HOME}/bin/java" -version 2>&1 | head -n 1)"
    if [[ "$ver" =~ \"(1[7-9]|[2-9][0-9]) ]]; then
      echo "${JAVA_HOME}"
      return 0
    fi
  fi

  local candidates=(
    "/Applications/Android Studio.app/Contents/jbr/Contents/Home"
    "/Applications/Android Studio Preview.app/Contents/jbr/Contents/Home"
    "${HOME}/Applications/Android Studio.app/Contents/jbr/Contents/Home"
    "/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
    "/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
    "/usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"
    "/usr/local/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
  )

  for c in "${candidates[@]}"; do
    if [[ -x "${c}/bin/java" ]]; then
      echo "${c}"
      return 0
    fi
  done
  return 1
}

JDK_HOME="$(resolve_jdk17)"
export JAVA_HOME="${JDK_HOME}"
export PATH="${JAVA_HOME}/bin:${PATH}"
export ANDROID_HOME="${ANDROID_HOME:-${HOME}/Library/Android/sdk}"

cd "${ROOT_DIR}"
if [[ $# -eq 0 ]]; then
  exec ./gradlew test assembleDebug
else
  exec ./gradlew "$@"
fi
