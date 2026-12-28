#!/bin/sh
# Runs the lock-down trial on the phone connected over USB. The phone must
# have no accounts. Usage: trial.sh setup | status | lock | unlock | block |
# allow | code CODE | link LINK | rules | time | suspend APP | resume APP | online | die |
# debugging-off | release | remove
set -eu
app=org.ascensionassociation.roamcompanion
here=$(cd "$(dirname "$0")" && pwd)
send() {
	adb shell am broadcast -n "$app/.TrialCommands" --include-stopped-packages --es do "$1" ${2:+--es app "'$2'"} |
		sed -n '/^Broadcast completed/,$p'
}
case "${1:-}" in
setup)
	# -t: debug builds are testOnly, so "remove" below works.
	adb install -t -r "$here/app/build/outputs/apk/debug/app-debug.apk"
	adb shell dpm set-device-owner "$app/.AdminReceiver"
	adb shell pm grant "$app" android.permission.PACKAGE_USAGE_STATS
	;;
# The way back if the app itself can't release the phone.
remove) adb shell dpm remove-active-admin "$app/.AdminReceiver" ;;
code | link | suspend | resume) send "$1" "$2" ;;
status | rules | time | lock | unlock | block | allow | online | die | debugging-off | release) send "$1" ;;
*)
	sed -n '2,5s/^# //p' "$0"
	exit 2
	;;
esac
