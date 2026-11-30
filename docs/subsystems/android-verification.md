# Android r5 verification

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
