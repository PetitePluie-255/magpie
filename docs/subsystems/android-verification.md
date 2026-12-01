# Android r5 verification

## r7: original page update UI

[Build 46635394942](https://github.com/PetitePluie-255/magpie/actions/runs/46635394942)
published [r7](https://github.com/PetitePluie-255/magpie/releases/tag/android-v0.1.5284-r7),
versionCode 1000007, with official core v0.1.5284. Its APK SHA-256 is
`5e09e091457759201b109cda08ab9bff1418b531abd793a5e39312ed18223462`.

The native header and extra page margin are gone. Actual Android 14 WebView
checks verified the original page pill opens the APK offer, the About row
can check/download, the APK version is fully visible, and desktop-only update
controls are hidden. Long-pressing the pill saved a three-day native quiet
deadline; About showed the quiet state and Show again restored the pill.
Initial checks did not open an unsolicited offer.

The isolated UI/config regression passed all cases. Restoring the previous
host made it fail with `Native update header still consumes page space`.
Settings instrumentation passed fresh defaults, one-time old-preview
migration, later user-hide preservation, explicit settings, stale core backup,
missing-base recovery and malformed-file protection. Restoring the previous
AtomicFile read behavior made the stale-backup case fail. The core's `.bak`
is a permanent last-good file, not a pending Android transaction; r7 no longer
restores it over valid current settings. This corrects the r5 implementation.

Eight release fixtures, actionlint, local signed build and the hosted build
passed. The page downloaded the actual r7 APK; native hash/package/version/
signer checks passed and Android's system installer upgraded the app. The
installed package reports r7/1000007, the new v0.1.5284 page started without
the extra header or an unnecessary update pill, and the gateway retained its
configured model. No paid model request was needed. Upstream Go/desktop
suites and all provider/plugin/background behavior remain unverified.

## Earlier r5 checks

Build [46443929241](https://github.com/PetitePluie-255/magpie/actions/runs/46443929241)
published [0.1.1-r5](https://github.com/PetitePluie-255/magpie/releases/tag/android-v0.1.5212-r5)
with Android versionCode 1000005 and official core v0.1.5212.

The real hosted build passed SDK setup, eight release fixtures, official core
digest validation, signing, APK identity/version validation and publication.
An earlier unchanged-source run skipped the build and release successfully.
Local actionlint and the native SDK build also passed.

Android 14 ARM64 instrumentation verified fresh defaults, preservation of
explicit and unknown settings, interrupted AtomicFile backup recovery, and
preservation/refusal of malformed settings. The backup regression failed on
the previous implementation and passed on the correction. An actual aapt
fixture reproduced the old manifest version being retained and confirmed
that --replace-version writes the requested release version.

The existing emulator app discovered r5 through GitHub's public release API,
downloaded the full APK through the explicitly selected fallback mirror,
and passed size, SHA-256, package, version and signer checks. Its native
install action requested unknown-source permission and opened Android's
system installer. The system successfully upgraded the app; the installed
package reports 0.1.1-r5 / 1000005. The new core started, Agents remained
visible, and the gateway retained its configured model after the upgrade.
No paid model request was required for this upgrade check.

Old r2/r4 artifacts were correctly rejected by the installer's version
check, because the original aapt invocation had retained preview version 2.
Those releases are superseded prereleases. r5 explicitly replaces and
validates the packaged version before publication.

This does not establish full upstream runtime compatibility. Upstream Go
and desktop suites, every provider/plugin/tool flow, long-running background
operation and vendor-specific Android battery restrictions were not tested.
DSH Go configuration remains manual; its private app data is not scanned.
