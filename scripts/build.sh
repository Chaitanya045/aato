#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ -z "${JAVA_HOME:-}" ] || [ ! -x "${JAVA_HOME}/bin/java" ]; then
  for _cand in \
    "$HOME/.local/share/mise/installs/java/temurin-21" \
    "/opt/android-studio/jbr" \
    "/usr/lib/jvm/java-21-openjdk"; do
    if [ -x "$_cand/bin/java" ]; then
      export JAVA_HOME="$_cand"
      break
    fi
  done
fi
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
cd "$ROOT"

MODE="${1:-debug}"
case "$MODE" in
  test)
    ./gradlew :core:test
    ;;
  debug)
    eval "$(python3 scripts/version.py dev)"
    ./gradlew :app:assembleDebug -PaatoVersionName="$VERSION_NAME" -PaatoVersionCode="$VERSION_CODE"
    ;;
  release)
    TAG="${2:-v$(cat AATO_VERSION)}"
    eval "$(python3 scripts/version.py stable "$TAG")"
    ./gradlew :app:assembleRelease -PaatoVersionName="$VERSION_NAME" -PaatoVersionCode="$VERSION_CODE"
    ;;
  *)
    echo "Usage: scripts/build.sh [test|debug|release [vX.Y.Z]]" >&2
    exit 1
    ;;
esac
