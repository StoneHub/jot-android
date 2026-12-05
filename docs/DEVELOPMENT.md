# Development and maintenance

This repository owns the Android app, its models/runtime integration and Android
validation. Jot for Mac is a sibling product, not a build dependency. Keep Android
changes here; use cross-links when a product decision affects both platforms.

## Check a change

1. Run `scripts/check.sh` locally. It prepares the checksum-pinned vendor archive,
   builds debug app/test APKs, runs unit tests and Android lint. Capture long logs
   under ignored `build/` and inspect the final result.
2. For native model/runtime changes, use a supported phone and run the synthetic
   instrumentation tests described in the README. Preserve the installed app's
   data and record the exact APK hash/device family. Actual voice quality and
   sustained energy use require separate physical acceptance.
3. Review changes independently when materially altering inference, privacy or
   native lifecycle. Back up completed work to the repository. Source publication
   does not authorize distributing vendor weights or signing credentials.

The **Android checks** GitHub workflow is manually triggered and requires no
phone. It validates build/unit/lint gates, not NPU execution. No recurring hosted
runner or automatic paid build is configured.

## Releases

`.github/workflows/release.yml` (manual only) calls the shared
[`StoneHub/fdroid` android-release workflow](https://github.com/StoneHub/fdroid/blob/main/.github/workflows/android-release.yml).
It builds the release APK, signs it with this app's own key (repo secrets
`ANDROID_*`, kept in the MacBook Pro Keychain) and checks the signer against the
pinned certificate, the versionName against the tag and the versionCode against
the previous release. Run it on a branch for a dry run. A public release needs
Monroe's go-ahead: then push a `vX.Y.Z` tag equal to `versionName` and run the
workflow on that tag (`gh workflow run release.yml --ref vX.Y.Z`). Never replace
the signing key once a release exists. `fastlane/metadata/android/en-US/` is the
store listing for Monroe's F-Droid repo.

## Keep it current

[The roadmap](ROADMAP.md) defines the current work.
[Issue #1](https://github.com/StoneHub/jot-android/issues/1) is the durable status
and next-action record.
After each evaluation or maintenance pass, update it with concrete findings and
links to fixes. Start with build failures, privacy regressions and model/runtime
compatibility; then dependency/security updates; then accepted product work.

Keep ONNX Runtime, QNN plugin, QAIRT and GenieX version changes coordinated. Verify
archive hashes and packaged native library parity. A newer dependency is not an
upgrade candidate until its model compatibility is tested. Use the built-in
synthetic sample for reproducible comparison; publish only sanitized measurements.

Current work: cleanup fidelity, runtime/weight size, real-device voice/energy and
foldable acceptance. Cross-app integration follows those findings. Capture new
work as an issue before broadening a maintenance run. A scheduled reminder, if
enabled, should report only new actionable findings and needs; recurring source
or device changes require their own scoped authorization.

## Origin

Android-only commits were extracted from `StoneHub/jot` at revision
`3503cd6a230e34dbda17269a19ac3c137d5397bb` with `git subtree split`; paths are now
at the repository root. The original implementation history is preserved. Mac
source and private development caches were excluded. The application ID remains
unchanged, so repository migration does not replace or reset the installed app.
