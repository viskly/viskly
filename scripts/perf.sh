#!/usr/bin/env bash
# Copyright (C) 2026 Karol Krawczyk
# SPDX-License-Identifier: GPL-3.0-only
# Runs the measurements behind docs/performance.md (PerfProbe in src/test).
#
#   ./scripts/perf.sh <models> <audio> startup [runs]            JVM start to a loaded model
#   ./scripts/perf.sh <models> <audio> memory  [dictations]      footprint, each model alone
#   ./scripts/perf.sh <models> <audio> latency [runs]            key release to paste
#   ./scripts/perf.sh <models> <audio> threads [rounds]          decoding time by thread count
#
# <models> is laid out like ~/.viskly/models and is only read. <audio> is what
# scripts/make-bench-audio.sh writes. Every figure comes from a JVM of its own, started
# with the options the packaged application has, plus whatever VISKLY_PERF_JAVA_OPTS adds:
# that is how a candidate set of options is compared with the shipped one. To compare
# heap options, VISKLY_PERF_HEAP_OPTS replaces the bundle's (empty for the JVM's defaults).
# VISKLY_PERF_MODELS narrows the models, space-separated catalogue ids.
#
# This does not start Viskly, and must not: the application listens for the shortcut and
# records whoever is at the keyboard. The probe builds the dictation path with stand-ins
# for the shortcut, the microphone and the paste.
#
# The load average is printed before every group of figures. On a machine that is busy the
# times are longer and less steady than the document says; the memory is not affected.

set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
MODELS="${1:?Usage: perf.sh <models> <audio> startup|memory|latency|threads [count]}"
AUDIO="${2:?Usage: perf.sh <models> <audio> startup|memory|latency|threads [count]}"
WHAT="${3:?Usage: perf.sh <models> <audio> startup|memory|latency|threads [count]}"
COUNT="${4:-}"
ALL="${VISKLY_PERF_MODELS:-large-v3-turbo-q5_0 small-q5_1 base-q5_1 parakeet-tdt-0.6b-v3-int8 moonshine-base-en}"

if [[ -z "${JAVA_HOME:-}" ]]; then
  JAVA_HOME="$(/usr/libexec/java_home -v 25)"
  export JAVA_HOME
fi
JAVA="${JAVA_HOME}/bin/java"

cd "${ROOT}"
if [[ "${VISKLY_PERF_SKIP_BUILD:-}" != true ]]; then
  echo "==> Compiling" >&2
  mvn -q -o test-compile dependency:build-classpath \
    -Dmdep.outputFile=target/perf-classpath.txt -Dmdep.includeScope=test >&2
fi
CLASSPATH="target/test-classes:target/classes:$(cat target/perf-classpath.txt)"

# The options of the bundle that matter to a measurement; see build-app.sh for the rest.
# VISKLY_PERF_HEAP_OPTS replaces the heap options, since the JVM refuses two collectors:
# set it to nothing for the JVM's own defaults, which is what the bundle had before.
# shellcheck disable=SC2206
OPTS=(--enable-native-access=ALL-UNNAMED -Xss4m ${VISKLY_PERF_HEAP_OPTS--XX:+UseSerialGC -Xms16m} ${VISKLY_PERF_JAVA_OPTS:-})

# A probe that fails says why and the rest go on: a model that will not load, or a graphics
# chip that refuses the work, should cost one line of the output and not the whole run.
probe() {
  local out
  if ! out="$("${JAVA}" "${OPTS[@]}" -cp "${CLASSPATH}" com.viskly.e2e.PerfProbe "$@" 2>&1)"; then
    echo "# failed: $1 ${*: -2}"
    echo "${out}" | grep -E 'Exception|Error' | head -3 | sed 's/^/#   /'
    return 0
  fi
  echo "${out}" | grep -E '^(startup|memory|latency|threads) ' || echo "# no result: $1 ${*: -2}"
}

installed() {
  local id
  for id in ${ALL}; do
    if [[ -e "${MODELS}/${id}" || -e "${MODELS}/ggml-${id}.bin" ]]; then
      echo "${id}"
    fi
  done
}

echo "# $(date '+%Y-%m-%d %H:%M') java options: ${OPTS[*]}"
case "${WHAT}" in
  startup)
    for id in none $(installed); do
      echo "# load: $(uptime | sed 's/.*load averages: //')"
      for _ in $(seq "${COUNT:-7}"); do probe startup "${MODELS}" "${id}"; done
    done
    ;;
  memory)
    for id in none $(installed); do
      echo "# load: $(uptime | sed 's/.*load averages: //')"
      probe memory "${MODELS}" "${AUDIO}" "${id}" "${COUNT:-20}"
    done
    ;;
  latency)
    for id in $(installed); do
      echo "# load: $(uptime | sed 's/.*load averages: //')"
      clips="short-en-01 en-05 en-08"
      [[ "${id}" == moonshine* ]] || clips="short-pl-01 pl-05 pl-08 ${clips}"
      for clip in ${clips}; do
        probe latency "${MODELS}" "${AUDIO}" "${id}" "${clip}" "${COUNT:-15}"
      done
    done
    ;;
  threads)
    for id in $(installed); do
      echo "# load: $(uptime | sed 's/.*load averages: //')"
      probe threads "${MODELS}" "${AUDIO}" "${id}" "${COUNT:-5}" 2,4,6,8
    done
    ;;
  *)
    echo "Unknown measurement: ${WHAT}"
    exit 1
    ;;
esac
