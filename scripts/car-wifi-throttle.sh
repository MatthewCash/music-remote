#!/usr/bin/env bash
set -eu
serial=${ANDROID_SERIAL:-R52WA0L5CDX}
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
adb=${ADB:-$root/build/android-sdk/platform-tools/adb}
key=ingress_rate_limit_bytes_per_second
case ${1:-status} in
  on) "$adb" -s "$serial" shell "settings delete global $key >/dev/null && settings put global $key 1024" ;;
  off) "$adb" -s "$serial" shell "settings delete global $key >/dev/null" ;;
  status) ;;
  *) echo 'Usage: bash scripts/car-wifi-throttle.sh [on|off|status]' >&2; exit 2 ;;
esac
"$adb" -s "$serial" shell "printf 'Configured bytes/sec: '; settings get global $key"
filters=$("$adb" -s "$serial" shell tc filter show dev wlan0 ingress)
case $filters in
  *'police '*"rate 8192bit"*) echo 'Wi-Fi cap: active (1 KiB/s)' ;;
  *) echo 'Wi-Fi cap: not active' ;;
esac
printf '%s\n' "$filters"
if [[ ${1:-status} == on && $filters != *'police '*"rate 8192bit"* ]]; then
  echo 'Setting applied, but Android did not install the Wi-Fi rate limit.' >&2
  exit 1
fi
