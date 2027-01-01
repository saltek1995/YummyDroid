#!/usr/bin/env bash
# Run only the local playback fixtures on an explicitly selected emulator.
set -euo pipefail
[[ "${ANDROID_SERIAL:-}" =~ ^emulator-[0-9]+$ ]] || { echo "Set ANDROID_SERIAL to a test emulator" >&2; exit 1; }
tests=(
  NativeRuntimeLoadTest
  NativeQualityJourneyTest
  YummyFrameJourneyTest
  TvPlayerRemoteTest
  TvHomeRemoteTest
  PausedPlaybackSelectionTest
  VoiceSelectionJourneyTest
  TvEpisodeJourneyTest
)
printf -v classes 'me.yummydroid.app.ui.%s,' "${tests[@]}"
output=$(adb shell am instrument --user 0 -w -e class "${classes%,}" \
  me.yummydroid.app.test/androidx.test.runner.AndroidJUnitRunner | tr -d '\r')
printf '%s\n' "$output"
# AndroidJUnitRunner can exit with status zero on assertion failure or an empty selection.
grep -Eq '^OK \([1-9][0-9]* tests?\)$' <<< "$output"
for test in "${tests[@]}"; do
  grep -Fq "me.yummydroid.app.ui.$test:." <<< "$output"
done
