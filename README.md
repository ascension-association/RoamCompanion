<img width="300" alt="Roam Companion logo: an astronaut riding a rocket with a shield on its side" src="branding/logo.png" />

# Roam Companion

Advanced [FLTR](https://github.com/ascension-association/FLTR) companion app for mobile devices.

This repository is just getting started: there is nothing to install yet, only a trial of the lock-down and the filter.

## Requirements

- **Android 11 or later** on the phone. Earlier versions can't be supported: Android 11 is the first that lets a management app keep itself from being force-stopped or having its data cleared.
- A [FLTR appliance](https://github.com/ascension-association/FLTR-appliance) at home.

## The trial

`android/` is a bare app that Android treats as the phone's device owner. It filters with FLTR's own block lists and safe search, on any network. It can be linked to an appliance and shows the rules set for its person there, but doesn't enforce time limits or bedtimes yet. The trial shows what Android lets a device owner lock, and what happens when someone tries to get around it. **Don't put it on a phone anyone depends on.**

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

The app has the same buttons, for when the phone isn't connected. Locking also sets the phone's Private DNS back to _Automatic_, as a provider chosen earlier would go around the filter. Locking the phone shows a six-digit recovery code once: write it down. While the phone is locked, the app asks for it before it unlocks or releases the phone, or allows the internet again. After five wrong codes it makes people wait before the next try: a minute at first, then up to an hour. Restarting the phone or changing its clock doesn't shorten the wait. The commands above don't ask for it, and they exist only in debug builds.

After a restart, a slow phone can take about ten seconds to load the block lists. Websites don't open until it has.

If the app can't release the phone, `./trial.sh remove` does it over USB; that works only for debug builds.

### Linking

Under its icon, the app is called _Roam_.

Linking needs an appliance and a FLTR app with linked phones (from FLTR 0.6.18), and both phones on the home network. In the FLTR app, open the person's page and tap _Add a phone_ under Roam Companion; on this phone, tap _Link to FLTR_ and scan the code, or open it with the camera app. A code works once, within 10 minutes. On a locked phone, linking needs the recovery code.

- The phone gets a key of its own, which only fetches its rules, and knows the appliance by its certificate, which the code names.
- The rules are signed with the family's key. The phone refuses rules that aren't, that are for another phone, or that are older than the ones it has, and keeps the last good ones when it can't reach the appliance.
- While the screen is on, changes arrive within seconds; with it off, the phone asks about every 15 minutes. So far it does that only on the home network.
- When a parent releases the phone in the FLTR app, it undoes everything as `release` does, and tells the appliance. After a restart, Android doesn't allow that until someone has unlocked the screen, so it happens then. Releasing it on the phone tells the appliance too.
- Releasing also ends Roam Companion's right to lock the phone, and linking it again doesn't bring that back: run `./trial.sh setup` again. Until then the app says the phone isn't protected, and so does the FLTR app (from FLTR 0.6.20).

`./trial.sh link "LINK"` links it with a code's text, and `./trial.sh rules` shows the rules.

## License

[MPL-2.0](LICENSE). The logo is not covered by it.
