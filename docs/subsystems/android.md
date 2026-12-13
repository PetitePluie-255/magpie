# Android APK host and releases

This fork's Android app wraps an Android ARM64 core built from the official
release's source tag with a structured-search compatibility patch. The
official binary is checksum-verified before source compilation. It does not use the desktop Wails host. [android/README.txt](../../android/README.txt)
contains build instructions, DSH Go configuration and current limitations.

## Responsibilities and source of truth

| Part | Responsibility | Source |
| --- | --- | --- |
| Foreground service | Own the executable, private HOME, gateway lifetime and notification | [CoreService.java](../../android/app/src/main/java/ai/magpie/android/CoreService.java) |
| Platform defaults | Before the core starts, default Agents to visible without overriding explicit gateway mode; disable unsupported core automatic updates | [AndroidDefaults.java](../../android/app/src/main/java/ai/magpie/android/AndroidDefaults.java) |
| Network adapter | Authenticated loopback proxy using Android DNS; HTTPS remains a TLS byte tunnel | [LoopbackProxy.java](../../android/app/src/main/java/ai/magpie/android/LoopbackProxy.java) |
| DSH Go discovery | Verify the installed engine manifest, mirror only allowlisted profile/model files, synchronize through a bounded root bridge | [DshGoBridge.java](../../android/app/src/main/java/ai/magpie/android/DshGoBridge.java), [android-dsh.js](../../android/app/src/main/assets/android-dsh.js) |
| Native window | Local authenticated WebView, external links in the browser, core updater requests redirected to the APK update entry | [MainActivity.java](../../android/app/src/main/java/ai/magpie/android/MainActivity.java) |
| Mobile layout | APK-local responsive install cards and a single native owner for system/keyboard insets | [android-layout.css](../../android/app/src/main/assets/android-layout.css), [MainActivity.java](../../android/app/src/main/java/ai/magpie/android/MainActivity.java) |
| APK updater | Read the fork release, compare Android version, download, verify SHA-256/package/version/signer, ask Android to install | [ApkUpdater.java](../../android/app/src/main/java/ai/magpie/android/ApkUpdater.java) |
| Release core | Verify the official asset, check out its source tag, apply and test the search patch, compile Android ARM64 and preserve both hashes | [core.json](../../android/core.json), [fetch_core.py](../../android/fetch_core.py), [build_core.py](../../android/build_core.py), [search-citations.patch](../../android/core-patches/search-citations.patch) |
| Build and publication | Build with SDK tools, sign with the persistent key, publish machine-readable metadata and APK | [build.py](../../android/build.py), [release.py](../../android/release.py), [workflow](../../.github/workflows/android-apk.yml) |

## State transitions and contracts

On Android 11 and later the window lays out edge-to-edge and the host applies
system bars, display cutout and keyboard insets exactly once. It consumes
those insets before the WebView, avoiding a second safe-area spacer. Earlier
Android versions retain the platform's fitted-window behavior. The local
page adapter installs an idempotent stylesheet on each page load. On narrow
or touch-screen layouts, agent install cards stack their identity and command
groups. Each command wraps inside a bounded grid with its own copy button;
copying still uses the original command string, not the visual line breaks.
The overrides stay in the APK and apply to downloaded official core assets.
Only the isolated `.lab` variant enables WebView debugging for emulator tests.

The service reads the current settings and applies platform settings atomically before starting the core.
The core's permanent `.bak` is read only when the base is absent; it must never
be interpreted as an Android AtomicFile transaction and restored over current
settings. Android writes through its own staging file and atomic rename,
leaving the core's backup intact. Malformed/unreadable current settings fail
without being overwritten.
Absent `gatewayMode` becomes `off`; an explicit `on` or automatic mode is
preserved. Unsupported core auto-update/download are disabled on each start.
A one-time private marker enables the page update pill previously forced off
by old APKs; later user choices are preserved.
On devices without DSH Go/root access, no cross-app configuration is written.

## Bundled plugin runtime

The APK packages the Android ARM64 Bun pinned in [bun.json](../../android/bun.json)
as `lib/arm64-v8a/libbun.so`. [fetch_bun.py](../../android/fetch_bun.py) verifies
the official release ZIP against Bun's published SHA-256 and verifies its one
named executable against a separate pinned hash before atomic replacement.
`build.py` verifies the executable again before packaging. Android's package
installer extracts it into `nativeLibraryDir` (`extractNativeLibs=true`), where
unprivileged app processes may execute it. Downloading a runtime into writable
app cache instead fails under Android SELinux even with its executable bit set.

`CoreService` requires that executable and sets the core's existing `MAGPIE_BUN`
override. This covers both package installation and the plugin host; upstream
runtime download/update is bypassed by that same override. Bun updates therefore
ship with an APK, while plugin package installation and updates remain owned by
the core. Old cached Bun files are unused, not migrated or deleted. Plugins run
as the app UID; root is not needed for them. Android compatibility of plugins
that require other commands or native addons remains a separate constraint.
Missing packaged Bun fails service startup rather than falling back to an
unexecutable cache download. CI downloads and verifies Bun before APK signing.
The host does not force `MAGPIE_NO_ACCOUNTS`: that upstream switch blocks
explicit plugin sign-ins as well as account discovery. The core owns the
Subscription accounts setting in Privacy; an explicit saved opt-out remains
effective across Android service restarts. Private HOME and Android's app
sandbox still bound file access; enabling plugin sign-in does not grant root.
The APK includes Bun's upstream license notice in `assets/bun-LICENSE.md`,
copied from the matching `bun-v1.4.2` source tag.

The emulator regression on Android 14 ARM64 compared r28's failed ElevenLabs
installation (`permission denied`, SELinux `execute_no_trans`) with the same
core plus bundled Bun. Installing `@magpie-community/opencode-elevenlabs-auth@0.1.2`
returned HTTP 200, exposed its ElevenLabs provider, and loaded that provider
again after app force-stop/relaunch. Both core and Bun remained `untrusted_app`
processes with SELinux Enforcing. No provider sign-in or model call was tested.
The network-free `test_bun.py` fixtures cover corrupt archive/executable rejection,
preservation of the previous runtime, and extraction of only the named member.
With that fixture installed on a rooted-adb emulator, run
`python3 android/tests/plugin_login_device.py --serial emulator-5554 --package ai.magpie.android`.
The test reads the local Web key without printing it, verifies the host has not
forced account discovery off, and submits an empty API key to exercise the
sign-in gate without saving an account or contacting a vendor. It checks both
privacy choices before and after service restart and restores the original
choice. On r29 it fails at the forced environment flag; with the login fix it
reaches normal `enter the key` validation when enabled and retains the original
subscription-disabled error when opted out. This does not verify OAuth callbacks
or complete an actual account sign-in.

## Root-backed DSH Go configuration

For the explicitly queried package `io.github.ccch1mneyyy.dsh_app`, the bridge
checks the actual installed engine manifest under `runtime/rootfs/opt/dsh`
and reads `runtime/rootfs/root/.dsh`. It imports only home-level model settings,
`.env`, `.credentials.yaml`, and each profile's Cordis definition/patch.
Sessions, attachments, databases, skills and instruction files are excluded.
The unprivileged gateway receives the private mirror via `DSH_HOME`; only the
bounded bridge uses `su -M` to cross Android's per-app mount isolation.

The page labels this verified runtime as DSH Go instead of treating its
absence from Android's PATH as an uninstalled CLI. The regular core retains
ownership of YAML/model semantics. Source state is refreshed read-only periodically; unsolicited core catalog
rewrites in the mirror are discarded, never published during discovery.
Normal page model/connect/disconnect operations reserve a bounded action
window and wait for synchronization
both before and after the core action. Requests for other agents are passed
through normally. Root failure is reported, not interpreted as empty config.

Each source write is staged, its input digest verified, its previous source
digest checked before replacement, and UID/GID/mode/SELinux label preserved.
An independent source edit detected during synchronization is retained and
reimported, with an error instead of reporting a successful model pick.
Backups live under the host's private `files/dsh-go-backups` directory.
Transactions are per file; this is not an atomic multi-file transaction with
the independently running DSH engine. CLI execution and Library/MCP/skills
or conversation synchronization across the two apps are outside this adapter.

The release workflow checks every six hours and on Android source pushes.
It compares the official asset digest and this fork's Android/workflow tree
fingerprint with the latest APK release. It skips an unchanged publication.
It follows released versions, not upstream main merges. An upstream
asset without a valid SHA-256 refuses a build. A failed read remains an error.

The release source is checked out from `yetone/magpie` at the exact stable
version tag. `build_core.py` applies the canonical overlay of helper/test files,
then [patch_core.py](../../android/patch_core.py) integrates it at explicit Go
declarations and decoder cases. Each integration anchor must occur once, and
all anchors are checked before either existing Go file is written. Neighboring
upstream statements, such as decoder item accounting, are preserved. This
avoids binding the compatibility logic to surrounding lines that change as
upstream evolves. The integration is formatted and its gateway regressions run
before cross-compiling. Missing/ambiguous anchors, overlay conflicts or test
failures stop publication. Future upstream fixes must be reviewed before
retiring the compatibility layer.

The workflow exposes preparation, regression testing and Android compilation
as separate `--stage` steps sharing `.local/core-source`. The default local
command still runs every stage in a temporary source directory. Compilation
checks that HEAD matches the planned release tag and keeps the original
official digest even when the build stage is retried. Python regression
fixtures cover insertion around new upstream statements and failure without
partial writes; gateway regressions include upstream response-item accounting.
The patch preserves native `url_citation` URLs, titles and summaries that Ark
places on message annotations when `action.sources` is absent. Whole-response
normalization carries those sources before removing citations without OpenAI's
required character offsets. Streaming decoding holds source-less searches until
their message/terminal annotations arrive, retaining each search invocation and
attaching response-wide citations to the last pending search. URLs in generated
prose are never promoted to search hits, and citations without a search do not
create one. Known action sources retain their existing handling.

The temporary core lock records `officialSha256`, the compiled `sha256`,
`coreSourceRevision` and `builtCoreVersion`. The update feed keeps the official
digest as `upstreamSha256` for release tracking and records the patched core's
digest separately. The source-built core identifies itself with the
`-android.search1` suffix. The original lock remains supported by build.py.

APK `versionCode` is `1000000 + github.run_number`. The build explicitly replaces manifest version attributes and checks the signed APK identity/version against the release plan before publication. Releases embed
`android-update.json` inside a machine marker in the release body as well
as publishing it as an asset. The native updater reads this via the GitHub
API, cross-checks the APK asset digest/size, and compares the Android
version, not the core's version. Package identity is fixed to the app;
URLs must name releases in the build's configured fork repository.

Opening the app checks at most once per six hours and silently updates the
original page pill; there is no extra native toolbar. The page's version row
allows an explicit check. Exact local update/check/install endpoints return
APK state or delegate to the native updater, while unrelated core endpoints
remain untouched. The APK state omits `current`, which the page would compare
against its core version and otherwise reload forever. Available and pending
APKs use the page's `found` state: clicking opens the native download/progress
dialog rather than the desktop restart path. Cached release metadata restores
the pill across app recreation; errors remain errors. A three-day native
quiet deadline supports the page's hide/show controls across releases.
The small Android page adapter displays the APK version and hides desktop-only
update policy/source controls and their inapplicable verification claims.
A user accepts a download. DownloadManager keeps the
download across activity recreation; saved metadata lets the app resume
validation. The app verifies the file again immediately before opening
Android's installer. Unknown-source permission and installation are always
confirmed through Android. No credential is required for the public feed.
The user can choose an APK-only fallback mirror (`gh-proxy.com`) when
GitHub's asset transport fails; metadata still comes from the fork's API
and every hash/package/version/signer check remains required. Download
control can cancel or replace a stalled request. The single executor
finishes the superseded monitor before publishing a replacement download.

The workflow signs with repository Secrets and checks the established
certificate fingerprint. Signing material, generated binaries, local
settings and credentials are ignored by git. The first update-capable APK
must be installed manually over the old preview; later APK upgrades retain
the same package and certificate.

## Failure behavior and verification

Unknown/incomplete metadata, a mismatched size/hash/package/version/signer,
or an unexpected repository prevents installation. Network/API failures
do not report the app as current. Download failures remove only the failed
download. Android background policy still governs the foreground service.
DSH Go can use the loopback gateway manually without root. With the root
bridge it is discovered from its real installed runtime/configuration. A
request recognized as `dsh` alone remains usage attribution.

Run `python3 -m unittest discover -s android/tests -p 'test_*.py' -v` for
network-free release fixtures and the README's isolated emulator command
for settings/UI regressions. CI validates compilation, APK signature and
ZIP alignment. A new core's full runtime behavior and native installer
flow require device verification; a successful build alone does not prove
those paths. The upstream Go and desktop browser suites are not run for
this Android-only wrapper. Source-core builds run the targeted gateway search,
whole-response and citation regressions before packaging. Full upstream Go and
desktop suites remain separate checks.

After installing and opening a `.lab` APK in an emulator, run
`ADB=/path/to/adb node android/tests/layout_device.cjs emulator-5554`
with Node 22 or later. It attaches only to that emulator's lab WebView,
checks five viewport sizes and five languages, verifies command/copy bounds,
proves that removing the adapter reproduces the overflow, and smoke-checks
Sessions, Library, Providers and Settings. It restores emulation and locale
and removes its temporary debug forward. This does not replace native inset,
rotation and keyboard checks on the emulator's Android window.
