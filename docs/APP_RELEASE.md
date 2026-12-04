# VoiceBag app releases

Version 1.2.0 starts the update channel for `dev.renakoni.voicebox`. Users install this baseline from GitHub. Later VoiceBag releases keep the same application ID (`dev.renakoni.voicebox`) and release signing key so existing Voicebox 1.2.0+ installations update in place.

1. Set `voiceboxVersionName` to the new `major.minor.patch` version and increase `voiceboxVersionCode` in `Android/gradle.properties`. Android and the update checker both use the code to order releases.
2. Commit the version change and build the signed ARM64 host with `:app:assembleRelease`. Build any changed backend packages separately. Pass the production ONNX Runtime AAR to the GPT bridge build when using a custom runtime. [Build and package verification](../Android/model/gptsovits/README.md)
3. Install the signed APK over the previous public app on a device with existing models. Install the GPT bridge offered on the Models page and confirm existing weights and shared resources are reused. Check V2 Pro, V2 Pro Plus, V4 and V5 Turbo. Smoke-test V4 at the default four steps and the upper limit of eight steps.
4. Name the APK `VoiceBag-<versionName>-arm64.apk`. Prepare the user-facing Markdown changelog, corresponding third-party sources and `SHA256SUMS.txt` with the APK checksum. For publication, create a draft release tagged `v<versionName>` at the build commit, attach the prepared files and publish the complete stable app release as **Latest**.

Voicebox 1.2.0–1.2.5 users can download the first stable VoiceBag APK from [GitHub Releases](https://github.com/Renakoni/VoiceBag/releases/latest) in a browser and install it over the existing app. The in-app updater in those versions cannot follow the repository rename.

The current updater checks GitHub’s public Latest release and the CNB stable index. It accepts both Voicebox and VoiceBag APK filenames. For GitHub releases it reads the version name and code from the release tag’s Gradle properties and displays the matching language section of that release’s notes. Follow the [release note format](../RELEASE_NOTES.md). For a higher version code it downloads the release APK, verifies the published size and SHA-256, checks its package name and version, and opens the Android installer for confirmation.

Publish ARM64 bridge packages separately, using tags such as `gptsovits-runtime-v<version>`. Attach each ZIP and its catalog, with the catalog pointing to the published ZIP. Keep component releases off GitHub’s Latest channel. The APK ships the default catalogs. For offline installation, place the matching ZIP in the app's external-files directory under `VoiceBoxImports/<backend>-runtime-v<version>/`, then install it from Models.

Voicebox 1.2.3 (app version code 14) uses GPT bridge contract 1. Voicebox 1.2.4 (app version code 16) uses contract 2 and pins GPT-SoVITS runtime v11. Publish the v11 component before the app so the bundled catalog can download it. Runtime v8 introduced contract 2, v9 added community imports, v10 restored the custom ONNX Runtime from the V4 port, and v11 preserves installed V4 and V5 vocoders during offline resource imports.
