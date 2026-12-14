# Contributing

Thanks for helping. This is a small hobby project tested on one drum kit, so the most
valuable contributions are reports from other hardware, and fixes for what they turn up.

## Reporting your setup

Use the [hardware report form](https://github.com/andymantell/drum-module/issues/new?template=hardware-report.yml),
even if the app didn't work for you. A failed setup is as useful as a working one.

To add your setup to the "Known working hardware" table in the README yourself, open a
pull request that adds one row and links your hardware report issue. Keep the
"Confirmed working" column to things you actually tried, and put everything else in
"Not confirmed / didn't work".

## Bugs and ideas

Use the [bug report](https://github.com/andymantell/drum-module/issues/new?template=bug-report.yml)
or [feature request](https://github.com/andymantell/drum-module/issues/new?template=feature-request.yml)
forms. For audio or MIDI problems, include the text from Setup > Advanced (the USB
driver's Probe/Start report and the Debug lines).

## Code

1. Fork the repository and branch from `main`.
2. Build and test (see "Building" in the README):

   ```sh
   sh app/src/test/cpp/run.sh      # native host tests, also run in CI
   ./gradlew testDebugUnitTest     # Java/Robolectric tests
   ./gradlew assembleRelease
   ```

3. Bump `versionCode` in `app/build.gradle` if you hand out a build to test, so it
   installs over the previous one.
4. Open a pull request against `main`. CI builds the APK and runs the native tests;
   the APK is attached to the run as the `drum-module-apk` artifact.

In the pull request description, say what changed, which tests you ran, and **what you
tested on real hardware and what you didn't** (phone, interface, module). Untested on
hardware is fine, as long as it says so.

Code notes:

- The audio thread (`DrumEngine::renderAudio` and the USB driver's render callback) must
  not allocate, lock or block. Settings reach it through atomics or `try_lock`.
- The UI is plain Android views in Java with no AndroidX, styled through `Skin.java`.
- New native engine pieces should come with a host test in `app/src/test/cpp/` added to
  `run.sh`.
- Keep dependencies to permissive licences (MIT, BSD, Apache, CC0). GPL and LGPL code
  can't be added.

## Kits and module presets

- **Store kits** must be free, with a stated licence that allows redistribution or
  direct download, and the store card must credit the author and link to the source.
  Follow the checklist in [docs/kit-store.md](docs/kit-store.md#adding-a-kit-to-the-store).
- **Module presets** need a source: the manufacturer's published default MIDI note map,
  or a "Learn my module" result from a real module (say which firmware). Add the source
  to [docs/midi-presets.md](docs/midi-presets.md).

## Licence

By contributing you agree that your contribution is released under the project's
[MIT licence](LICENSE).
