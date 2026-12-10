# Releasing

## OmaLauncher++

OmaLauncher++ is released on GitHub only, as the `foss` flavor's APK built
locally from `main` and tagged `v<versionName>` (`v1.0.0`). Its settings ask
this repo's GitHub releases for a newer version, counting only releases that
aren't marked pre-release. Every release is signed with the same
key, the one `keystore.properties` points at: a different key and phones can't
update, so never change it.

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, and add the
   release to `CHANGELOG.md`.
2. Build and test:

   ```sh
   ./scripts/fetch-proot.sh
   ./gradlew :owl:test :app:testFossDebugUnitTest :app:assembleFossRelease
   cp app/build/outputs/apk/foss/release/app-foss-release.apk omalauncher.pp-v1.0.0.apk
   sha256sum omalauncher.pp-v1.0.0.apk > SHA256SUMS
   ```

3. Tag and publish:

   ```sh
   git tag v1.0.0 && git push origin main v1.0.0
   gh release create v1.0.0 omalauncher.pp-v1.0.0.apk SHA256SUMS --title "OmaLauncher++ 1.0.0"
   ```

## Omalauncher on Play

What follows is how Omalauncher, which OmaLauncher++ forks, is released to
Play. It doesn't apply to OmaLauncher++.

The Play listing lives in `fastlane/metadata/android/en-US` (title, short and
full description, `changelogs/<versionCode>.txt`, images). Publishing runs
locally; only the maintainer can upload. Release builds are signed with the upload key described in
`keystore.properties` at the repo root (gitignored), otherwise with the debug
key, which Play rejects:

```properties
storeFile=../omalauncher-upload.jks
storePassword=...
keyAlias=upload
keyPassword=...
```

`storeFile` is relative to the repo root; keep the keystore outside it.
fastlane needs the Play service-account key at `fastlane/play-store-key.json`
(gitignored).

```sh
./scripts/fetch-proot.sh                  # jniLibs aren't in git; a release build fails without them
./scripts/fetch-ghostty-vt.sh             # omaterminal's engine; without it the build has foot only
JAVA_HOME=<JDK 17> ./scripts/fetch-sherpa.sh  # voice's sherpa-onnx; the app doesn't build without it
bundle exec fastlane android metadata     # listing text and images only
bundle exec fastlane android internal     # build + upload to internal testing
bundle exec fastlane android promote      # internal -> production
bundle exec fastlane android deploy       # build + upload straight to production
git tag v<versionName> && git push origin v<versionName>
```

Before `deploy` or `promote`, run `scripts/release-smoke.sh <adb serial>` with the release APK
(`./gradlew :app:assembleFossRelease`) on a phone or emulator whose install has Linux, a coding
agent and settings changed from their defaults. It cold-starts the build many times in several
languages and fails on a crash. A debug build is not enough: 1.9.0's startup crash only showed
in a release build with Linux and an agent, in a language Parakeet knows.

In Omalauncher's repo the tag starts its `.github/workflows/release.yml` (not
kept in OmaLauncher++): it runs the tests, builds the
signed APK and attaches it to a GitHub release with `SHA256SUMS` and the R8
`mapping.txt`, using `changelogs/<versionCode>.txt` as the notes (it fails
without one). That APK is the `foss` build, without Play's closed-source in-app
update library, so F-Droid can build the same thing; fastlane uploads the `play`
build. Their R8 mappings differ, so the release carries both:
`mapping-<version>.txt` for the APK and `mapping-play-<version>.txt`, which
retraces Play crashes (the workflow builds the play AAB for it; the same commit
gives the same mapping as the one fastlane uploaded). A trace's `r8-map-id`
matches the `# pg_map_id` at the top of the right one.

Once the workflow has published the release, install its APK over an existing install with
`adb install -r` on a phone with Play Protect on, and do it before announcing the release.
Play Protect blocked the GitHub APKs of 1.2.0, 1.3.0 and 1.7.0 as "Harmful app blocked", while
the releases around them passed. Its verdict comes from Google's servers, so only installing
the exact file shows it. If it is blocked, upload the APK to VirusTotal (the appeal asks for
its SHA-256 there) and file it at
<https://support.google.com/googleplay/android-developer/contact/protectappeals>, one APK per
appeal. On VirusTotal only DrWeb flags those APKs, as `Tool.Linux.Proot.1`: say that proot is
what the app bundles to run Linux without root.

Bump `versionCode` for every upload and add its changelog. When releasing, add the
release's most important changes, from the commits since the last one, to
`CHANGELOG.md` under "Unreleased", and retitle that section with the version.

## Store assets

- `art/`: the SVG masters. `scripts/make-icons.sh` renders the app and agent
  icons from them, including the Play Store icon; the feature graphic is
  exported by hand to `fastlane/metadata/android/en-US/images/featureGraphic.png`.
- `store/screenshots/`: `frame.html` adds the captions and frames to the raw
  captures in `raw/`; `scripts/render-screenshots.sh` renders the Play
  screenshots from it (needs Google Chrome).
- `store/omalauncher.txt`: the source of the privacy policy that the
  listing links to. Upload the new version before releasing a build that
  changes what the app accesses.
- `store/foreground-service-demo.mp4`: the recording for Play's
  foreground-service declaration.

## New permissions

A permission the last Play release didn't have sends the next one through a
fresh review, so ship the privacy policy that explains it first.
`ACCESS_HIDDEN_PROFILES` (the private space, Android 15+) is a normal
permission: Play has no declaration form for it, but Android asks a launcher
holding it to keep the private space's apps in a container of their own, let
the user lock and unlock it and hide it while locked, and show none of its apps
while it's locked, search included. The drawer's private tab does all of it,
and private apps stay off home and out of app usage and `android.apps`; keep it
that way when changing the drawer or what widgets see. To check before an
upload: set up a private space on an Android 15+ phone or emulator, make
Omalauncher the home app, and lock, unlock, hide and search it.

Widget store previews are made with `scripts/store-previews.sh`; see its header.
