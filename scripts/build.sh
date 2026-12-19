#!/usr/bin/env bash
# Build Possession against the Paper version and public API of ../epicai_core.
# EPIC_AI_CORE_ROOT selects another checkout. EPIC_AI_CORE_API_JAR selects an
# existing jar instead of rebuilding Core's API. Forward Gradle arguments to
# Possession only after resolving both inputs successfully.
set -euo pipefail

readonly PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
default_core_root="${PROJECT_ROOT}/../epicai_core"
readonly CORE_ROOT="$(cd "${EPIC_AI_CORE_ROOT:-${default_core_root}}" && pwd)"

fail() {
  printf 'possession_build=failed %s\n' "$1" >&2
  exit 1
}

[[ -f "${CORE_ROOT}/gradle.properties" ]] \
  || fail "EpicAI-Core checkout not found at ${CORE_ROOT}"
paper_api="$(awk -F= '$1 == "paperApiVersion" {print $2; exit}' "${CORE_ROOT}/gradle.properties")"
[[ -n "${paper_api}" ]] || fail "Core's gradle.properties has no paperApiVersion"
if [[ -n "${EPIC_AI_CORE_API_JAR:-}" ]]; then
  api_jar="${EPIC_AI_CORE_API_JAR}"
  [[ -f "${api_jar}" ]] || fail "EPIC_AI_CORE_API_JAR does not exist: ${api_jar}"
else
  core_version="$(sed -n 's/.*CURRENT = new ApiVersion(\([0-9]*\), \([0-9]*\)).*/\1.\2.0/p' \
    "${CORE_ROOT}/src/main/java/ai/epic/core/api/ApiVersion.java" | head -1)"
  [[ -n "${core_version}" ]] || fail "Core's ApiVersion.java declares no CURRENT version"
  api_jar="${CORE_ROOT}/build/libs/epicai-core-api-${core_version}.jar"
  (cd "${CORE_ROOT}" && ./gradlew apiJar)
  [[ -f "${api_jar}" ]] || fail "Core's apiJar did not produce ${api_jar}"
fi

tasks=("$@")
(( ${#tasks[@]} > 0 )) || tasks=(build)

cd "${PROJECT_ROOT}"
echo "[possession_build] Paper API ${paper_api}, Core API ${api_jar}"
exec ./gradlew "${tasks[@]}" -PpaperApiVersion="${paper_api}" -PepicAiCoreApiJar="${api_jar}"
