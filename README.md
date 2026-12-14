<p align="center"><img src="art/droneboard-icon-512.png" width="128" alt="Droneboard icon"></p>

# Starling Keyboard

Starling Keyboard is a GPL-3.0-only fork of [Droneboard 1.0.2](https://github.com/jooray/droneboard). It starts with a German QWERTZ layout and English (US) suggestions on the same keyboard. You can change both languages in settings. The keyboard has no `INTERNET` permission.

## Languages

Czech, Slovak, English, German, Spanish, Dutch and Hungarian, plus Slovak and Czech without diacritics (for people who type "dakujem" and "muze"). Each has swipe typing, neural next-word prediction and emoji search, and any of them can be mixed in one keyboard. German and Hungarian use QWERTZ, Spanish has the ñ key, as in Gboard. HeliBoard's layouts and tap-typing dictionaries for other languages are still there.

## What works today

- **Swipe typing in several languages at once,** e.g. Slovak, German and English without switching. It runs on the [FUTO Swipe](https://gitlab.futo.org/keyboard/swipe-library) encoder with our own decoding:
  - the dictionary is searched by base letters and the accents are added afterwards;
  - the previous word re-ranks the candidates;
  - swiping over a key with an accent (ñ, ü) counts as its base letter;
  - a live preview runs while you swipe.
- **Starling dictation** on Android 13 and later. Tap the pinned microphone to start and tap again to stop. In Voice dictation settings, choose Direct for immediate insertion, Draft or Message to review the text, or use the Starling Mobile default.
  - The keyboard streams 16 kHz mono PCM16 to a signature-matched Starling Mobile service. Bluetooth headsets, LE Audio and hearing aids are supported. If the headset stays silent, recording switches to the phone.
  - Tap a word in a draft to select it. You can delete it, undo a decision, switch between raw and edited text, insert the draft or cancel. Leaving the editor or rotating the phone cancels the session.
- **The Gboard look and defaults:**
  - Material You colors, rounded keys, pill-shaped enter and `?123` keys;
  - Gboard's order of long-press characters;
  - a number row in password fields;
  - the word you typed in the middle of the strip;
  - suggestions without silent autocorrection.
- **Next-word prediction with a small neural network on the phone,** for every language above. The model sees the text before the cursor and predicts only in the languages you enabled; words you have typed before also count. Trigram (word-triple) statistics back it up, and completion ignores accents ("dak" offers "ďakujem").
- **Emoji:** search the emoji panel by any part of a word in any of these languages ("ocket" finds 🚀). A matching emoji also appears in the strip while you type.
- **A compact keyboard on tablets and unfolded foldables** that you resize and move with handles.
- **Space bar long-press** moves the cursor like a trackpad, or switches the language if you prefer.
- **Clipboard history, split and one-handed layouts, themes, custom layouts and a physical keyboard,** all inherited from HeliBoard.
- **Swipe recording for tuning:** an optional screen shows words for you to swipe and saves the gestures to a local file. The `tools/swipe-replay` tool replays them through the exact decoder.

## How good is the swipe?

| Test | Top-1 | Top-3 |
|---|---|---|
| Czech gestures, Google gesture library (as in HeliBoard) | 82.4 % | 96.3 % |
| Czech gestures, Droneboard with its own Czech dictionary | 78.6 % | 92.6 % |
| Real phone, 106 prompted Slovak and English words | 82.1 % | 94.3 % |

These numbers come from the offline gesture set "sink-or-swipe" (1,872 Czech gestures, QWERTZ and QWERTY) and from one person's recordings. The gesture words were drawn from the dictionary the Google row uses; 2.3 % of them are rare words that Droneboard's open-data Czech list lacks. On the words it knows, Droneboard gets 79.8 % / 94.0 %. None of these gestures has sentence context, which is where the trigrams help most. Treat the numbers as a direction, not a promise.

## Planned

- More languages, with the same swipe dictionaries and neural prediction.
- A clipboard chip for fresh links, e-mails and one-time codes, like Gboard's.
- Hold A/X/C/V/Z/Y for select all, cut, copy, paste, undo and redo.
- A "fix sentence" button backed by a small on-device model.
- A geek mode with a terminal row and snippets for AI agents. It will be off by default.

## Install

Install the keyboard APK, enable Starling Keyboard in Android keyboard settings, then select it as your input method. For full dictation support, install Starling Mobile signed with the same certificate. When the signatures differ, the keyboard offers a one-time choice to use Starling Mobile’s standard speech recognizer in non-private fields.

## Building

```sh
# Use JDK 21 for the Android 36 Robolectric tests.
./gradlew :app:assembleDebugNoMinify --no-daemon
./gradlew :app:testDebugUnitTest --no-daemon --tests 'helium314.keyboard.latin.voice.*'
```

Install Android SDK 37 and NDK 28.2.13676358. Release signing reads `signing.properties` via `APP_SIGNING_PROPERTIES` or `~/.apk-signing-keystore/signing.properties`. Environment overrides are `STARLING_ANDROID_KEYSTORE`, `STARLING_ANDROID_KEYSTORE_PASSWORD`, `STARLING_ANDROID_KEY_ALIAS` and `STARLING_ANDROID_KEY_PASSWORD`.

The native swipe library is prebuilt in `app/src/main/jniLibs`. Rebuild it with `tools/build-swipe-lib.sh`. The APK ships the ARM libraries only; for an emulator add `x86_64` to `abiFilters` in `app/build.gradle.kts`. The Droneboard dictionaries (Slovak, Czech, English, German, Spanish, Dutch, Hungarian) are rebuilt from open data with the scripts in `tools/dicts`.

## Privacy

- No `INTERNET` permission, no analytics, no crash reporting.
- The keyboard downloads nothing. Extra dictionaries are imported from a file, see [docs/dictionaries.md](docs/dictionaries.md).
- The keyboard writes no dictation recordings to disk and never copies dictated text to the clipboard. It never uses the system default recognizer.
- Password fields disable the microphone. Incognito fields and apps requesting no personalized learning use only ephemeral, verbatim Starling IPC without dictation previews, surrounding text or draft storage.
- Clipboard history and gesture recording are off by default.
- Contacts in suggestions are optional and off by default.

## Contributing

Droneboard is built with AI assistance, and AI-assisted contributions are welcome. Issues and pull requests too. Anyone may take any part of it under the license.

## Credits

- Droneboard started as a fork of [HeliBoard](https://github.com/HeliBorg/HeliBoard), which is based on [OpenBoard](https://github.com/openboard-team/openboard) and AOSP LatinIME. Thank you to everyone who built them.
- Swipe typing is powered by FUTO Swipe ([swipe-library](https://gitlab.futo.org/keyboard/swipe-library), GPL-3.0). The model weights are under the FUTO Model Weights License.
- The Bluetooth and LE Audio recording comes from [Third Ear](https://github.com/jooray/third-ear) ([website](https://cypherpunk.today/third-ear/), [Zapstore](https://zapstore.dev/apps/app.thirdear)) by the same author, relicensed under GPL-3.0 for Droneboard.
- The word lists come from [FineWeb-2](https://huggingface.co/datasets/HuggingFaceFW/fineweb-2) (ODC-By), and for Czech also from [Wikipedia](https://huggingface.co/datasets/wikimedia/wikipedia) (CC BY-SA), filtered through Hunspell dictionaries.
- The emoji dictionaries come from [aosp-dictionaries](https://codeberg.org/Helium314/aosp-dictionaries). They are built from Unicode CLDR annotations (Unicode License v3) and Signal's emoji search data (AGPL-3.0).

## License

GPL-3.0-only, see [LICENSE](LICENSE). Some files are under Apache-2.0 or CC-BY-SA-4.0, as their headers say (`LICENSE-Apache-2.0`, `LICENSE-CC-BY-SA-4.0`). The Starling v1 AIDL and wire constants are vendored under MIT. Third-party model weights keep their own licenses.
