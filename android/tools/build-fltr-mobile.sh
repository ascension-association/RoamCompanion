#!/bin/sh
# Builds the phone's filter, the one in the FLTR app, as an AAR, at the
# path given as $1: FLTR-appliance's mobile/ package at the commit in
# tools/appliance.version, bound with gomobile for arm64 phones. It needs
# the Android SDK (ANDROID_HOME) with an NDK in it, or ANDROID_NDK_HOME.
# FLTR_APPLIANCE_DIR builds from a local checkout instead, for trying
# changes before they're pushed.
set -eu
out="$1"
here=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$(dirname "$out")"
export GOTOOLCHAIN="${GOTOOLCHAIN:-auto}"
if [ -z "${ANDROID_NDK_HOME:-}" ] && [ -d "${ANDROID_HOME:-}/ndk" ]; then
	ANDROID_NDK_HOME="$ANDROID_HOME/ndk/$(ls "$ANDROID_HOME/ndk" | sort -V | tail -n 1)"
	export ANDROID_NDK_HOME
fi
# gomobile runs gobind from the PATH: build both from the module's own version.
bin=$(mktemp -d)
bind() {
	go build -o "$bin/" golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
	PATH="$bin:$PATH" "$bin/gomobile" bind -target=android/arm64 -androidapi 26 \
		-javapkg org.ascensionassociation.fltr.filter -trimpath -ldflags="-s -w" \
		-o "$out" "$1"
	rm -f "${out%.aar}-sources.jar"
}
if [ -n "${FLTR_APPLIANCE_DIR:-}" ]; then
	cd "$FLTR_APPLIANCE_DIR"
	bind ./mobile
	rm -rf "$bin"
	exit 0
fi
commit=$(tr -d '[:space:]' < "$here/appliance.version")
work=$(mktemp -d)
trap 'rm -rf "$work" "$bin"' EXIT
cd "$work"
go mod init fltr-mobile-build >/dev/null 2>&1
if ! log=$(GOFLAGS=-mod=mod go get "github.com/ascension-association/FLTR-appliance@$commit" golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind 2>&1 && go get -tool golang.org/x/mobile/cmd/gobind 2>&1); then
	echo "$log" >&2
	exit 1
fi
GOFLAGS=-mod=mod bind github.com/ascension-association/FLTR-appliance/mobile
