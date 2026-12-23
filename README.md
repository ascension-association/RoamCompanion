<img width="300" alt="RoamCompanion logo: an astronaut and a tiger" src="branding/logo.png" />

# RoamCompanion

Advanced [FLTR](https://github.com/ascension-association/FLTR) companion app for mobile devices.

This repository is just getting started: there is nothing to install yet, only a trial of the lock-down and the filter.

## Requirements

- **Android 11 or later** on the phone. Earlier versions can't be supported: Android 11 is the first that lets a management app keep itself from being force-stopped or having its data cleared.
- A [FLTR appliance](https://github.com/ascension-association/FLTR-appliance) at home.

## The trial

`android/` is a bare app that Android treats as the phone's device owner. It filters with FLTR's own block lists and safe search, on any network. It has no time limits or link to an appliance yet; it shows what Android lets a device owner lock, and what happens when someone tries to get around it. **Don't put it on a phone anyone depends on.**

It needs a phone with no accounts on it, connected over USB with USB debugging on. Building needs Go and the Android NDK, for [FLTR's filter](https://github.com/ascension-association/FLTR-appliance/tree/main/mobile):

```sh
cd android
./gradlew assembleDebug
./trial.sh setup    # install, and make it the device owner
./trial.sh lock     # apply every restriction except the one on USB debugging, and print the recovery code
./trial.sh status
./trial.sh block    # stop the internet for every other app; "allow" brings it back
./trial.sh release  # undo everything and stop managing the phone
```

The app has the same buttons, for when the phone isn't connected. Locking the phone shows an eight-digit recovery code once: write it down. While the phone is locked, the app asks for it before it unlocks or releases the phone, or allows the internet again. After five wrong codes it makes people wait before the next try: a minute at first, then up to an hour. Restarting the phone or changing its clock doesn't shorten the wait. The commands above don't ask for it, and they exist only in debug builds.

After a restart, a slow phone can take about ten seconds to load the block lists. Websites don't open until it has.

If the app can't release the phone, `./trial.sh remove` does it over USB; that works only for debug builds.

## License

[MPL-2.0](LICENSE). The logo is not covered by it: it's licensed from [Catalyst Vibes](https://catalystvibes.com/), and may not be redistributed on its own.
