#!/usr/bin/env bash
# Used only by the isolated hosted instrumentation runner, never by a personal install.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
cd "$(dirname "$0")/../.."
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 36
shopt -s nullglob
case "${1:-}" in
    firebase)
        package=es.codeoverdose.taskify.emulator
        apks=(android/firebaseSandbox/build/outputs/apk/debug/*.apk)
        ;;
    candidate)
        package=es.codeoverdose.taskify
        apks=(android/taskify/build/outputs/apk/debug/*.apk)
        ;;
    fixture)
        package=es.codeoverdose.taskify.personalfixture
        apks=(android/taskifyPersonal/build/outputs/apk/fixture/debug/*.apk)
        ;;
    *) echo 'Unknown synthetic test APK'; exit 1 ;;
esac
test "${#apks[@]}" -eq 1
# Gradle subsequently installs the same prebuilt debug APK and test suite.
# This does not modify the emulator's system language or app runtime defaults.
adb install -r "${apks[0]}"
adb shell cmd locale set-app-locales "$package" --user 0 --locales es
adb shell cmd locale get-app-locales "$package" --user 0 | grep -F '[es]'
