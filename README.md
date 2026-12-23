# RoamCompanion

Advanced [FLTR](https://github.com/ascension-association/FLTR) companion app for mobile devices.

This repository is just getting started: there is nothing to install yet, only a trial of the lock-down.

## Requirements

- **Android 11 or later** on the phone. Earlier versions can't be supported: Android 11 is the first that lets a management app keep itself from being force-stopped or having its data cleared.
- A [FLTR appliance](https://github.com/ascension-association/FLTR-appliance) at home.

## The trial

`android/` is a bare app that Android treats as the phone's device owner. It has no filter, time limits or link to an appliance yet; it shows what Android lets a device owner lock, and what happens when someone tries to get around it. **Don't put it on a phone anyone depends on.**

It needs a phone with no accounts on it, connected over USB with USB debugging on:

```sh
cd android
./gradlew assembleDebug
./trial.sh setup    # install, and make it the device owner
./trial.sh lock     # apply every restriction except the one on USB debugging
./trial.sh status
./trial.sh block    # stop the internet for every other app; "allow" brings it back
./trial.sh release  # undo everything and stop managing the phone
```

The app has the same buttons, for when the phone isn't connected. If the app can't release the phone, `./trial.sh remove` does it over USB; that works only for debug builds.

## License

[MPL-2.0](LICENSE)
