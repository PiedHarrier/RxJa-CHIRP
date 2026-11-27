# UV-K1 RxJa Memory implementation status

This patch adds a native Android memory-channel tool for the UV-K1 RxJa / F4HWN v5+ firmware family.

## Implemented

- Native Android Memory channels screen linked from the home screen.
- Radio read of the complete RxJa memory image (`0x0000` through `0x886D`).
- Firmware guard: requires an `F4HWN v5` or later device-info string.
- RxJa capability query (`0x0748` / `0x0749`) for Shift_JIS channel-name support and Japanese character data.
- Binary channel-map port: 1,024 channel slots, 16-byte channel records, 10-byte Shift_JIS names, channel attributes, scan-list IDs and scan-list name region.
- Local channel editing, add/delete/clear/filter, CHIRP-style CSV import/export.
- Radio write based on a fresh read of the radio immediately before writing.
- Differential writes only: 8-byte-sized runs, maximum 128 bytes, never crossing a 4 KiB sector; names and channel records are written before attributes.
- Full binary backup saved in the app's private files directory before the first write.
- Read-back verification of every written block, followed by radio reboot.
- RxJa firmware-font Shift_JIS mapping for Japanese channel names, with validation at a maximum of 10 encoded bytes.
- CSV UTF-8/Shift_JIS import and UTF-8 BOM export; CTCSS/DCS and scan-list fields are mapped for CHIRP-style CSV.

## Important operating notes

- Writing makes the radio match the complete table. A channel present in the radio but absent from the table is deleted. The confirmation dialog states this explicitly.
- The backup is saved in app-private storage (`files/uvk1-memory-backup-*.bin`). It is not automatically copied to Downloads.
- The editor exposes the common channel fields. Fields not directly editable in the current UI are retained from the radio's raw channel record when a channel was read first.
- Scan-list labels/preset frequency lists and the complete RxJa CSV warning/report UX are not yet ported.
- Hardware communication has not yet been tested against a physical UV-K1 RxJa radio. Treat the first write as unverified until tested on a spare/test radio with a saved backup.

## Build on Ubuntu/Linux

Requirements: JDK 17+, Android SDK platform 35, Android build-tools 35.0.0.

```bash
export ANDROID_SDK_ROOT="$HOME/Android/Sdk" # adjust to your SDK path
cd android-port
./build-linux.sh
```

The APK is written to `android-port/apk/RxJa-Tools-1.3.0.apk`.

The first build creates a local development keystore. Keep that keystore if you want to install updates over the same app; replacing it changes the signing identity.

## UI adjustment

- The About card has been removed from the Studio section of the home screen.
- The `about` route is disabled; unknown routes are ignored rather than falling back to About.
- `AboutScreen.java` remains in the source tree but is unreachable from the app navigation.


## Additional RxJa integration in Android 1.3.0

- RxJa release manifest integration from `https://dosei.github.io/uvk1-japanese/tools/firmware/index.json`.
- Firmware and matching `ja_res.bin` are downloaded together and checked against manifest SHA-256 values before DFU flashing.
- After the firmware restarts, Android checks RxJa capability, uploads the matching resource using `0x0514/0x0515`, `0x0744/0x0745`, and `0x0746/0x0747`, writes `JF03` last, then reads back and verifies the complete image.
- Standalone Japanese-data screen validates `JF03` and format version 3 and only operates against a running RxJa firmware.
- Bundled `web/presets/jp-common.csv` (299 entries) can be loaded into the memory-channel editor. It replaces the local editor table only; it does not write to the radio until the user explicitly chooses Write radio.
- Overlay app probing is refused when RxJa capability is detected because RxJa does not provide the F4HWN overlay-app mechanism and the region overlaps the Japanese resource storage.
- Basic FM station editor: reads the `0xD000` header, 100 frequency slots at `0xD008`, and 100 × 20-byte Shift_JIS names at `0xE000`; supports local edits, ordered differential writes (names → frequencies → header), read-back verification, backup export and reboot.

Still not ported from the browser RxJa Tools: scan-list label editing and the complete channel-CSV warning/report UX. No physical-radio test has been performed for the new Japanese-resource transfer; do not treat the code as hardware-validated until tested on a spare radio with a calibration backup.
