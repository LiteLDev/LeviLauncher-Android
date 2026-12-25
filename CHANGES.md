# Changes from LeviLaunchroid

Base commit: `b2be0e4bf9c44631a24d595f4c900ffed12e637c` (`LiteLDev/LeviLaunchroid`)
Branch: `vanta/main`

## Fase 0 - Baseline
- Added `NOTICE` and `CHANGES.md` (Apache 2.0 fork attribution and licensing notes).
- `app/build.gradle`: guarded optional `libs/discord_partner_sdk.aar` and gated Crashlytics uploads on a non-placeholder `app/google-services.json`.
- `app/src/main/java/org/levimc/launcher/core/discord/DiscordPresence.java`: invoked `DiscordSocialSdkInit.setEngineActivity(Activity)` via reflection so baseline compiled without the private AAR.
- `.github/workflows/android.yml`: skipped missing private Discord SDK with warning and ran `assembleDebug` + `:app:testDebugUnitTest` on CI.

## Fase 1 - Rebrand
- `app/build.gradle`:
  - Changed `applicationId` to `com.kyyinfinite.vanta` while keeping `namespace 'org.levimc.launcher'`, Java package `org.levimc.launcher`, and module `:minecraft` untouched.
  - Changed beta `app_name` to `Vanta Launcher Beta` and configured APK filenames as `VantaLauncher-<buildType>-<versionName>[-unsigned].apk`.
  - Kept `SKIP_PLAY_STORE_CHECK` hardcoded to `false` in `defaultConfig` and `debug`.
  - Removed `google-services` and `firebase-crashlytics` plugins, Firebase/Crashlytics/Play Games v2 dependencies, Discord properties/BuildConfig fields, and `curseforge-debug-apikey.bin` XOR fallback logic.
- `build.gradle`: removed `google-services` and `firebase-crashlytics` plugin declarations.
- Removed `discord.properties`, `app/curseforge-debug-apikey.bin`, `.github/workflows/publish-news.yml`, `resources/launcher/news.json`, `core/discord/*`, `core/news/*`, `NewsActivity`, `NewsAdapter`, and news/changelog layouts.
- `app/src/main/AndroidManifest.xml`: removed Discord queries/overrides, `com.google.android.gms.games.APP_ID`, `LauncherNewsMessagingService`, `NewsActivity`, and default-app `com.google.firebase.provider.FirebaseInitProvider` (`tools:node="remove"` without touching `:minecraft`). Confirmed `FileProvider` already uses `${applicationId}.fileprovider`.
- `CrashReporter.kt` & `CrashActivity.kt`: removed Firebase Crashlytics integration while preserving local XCrash logging.
- `MinecraftActivity.kt`: cleared hardcoded upstream Firebase fallback project/sender IDs (kept reading game APK resources if present).
- `Application.kt`, `MinecraftProcessRestarter.kt`, `BaseActivity.java`, `MainActivity.java`, `SettingsActivity.java`, `FeatureSettings.java`, `shell_account_cluster.xml`, `view_settings_sections.xml`, `app/proguard-rules.pro`: removed Discord, News, ChangelogManager, and Crashlytics upload/privacy tab callers and UI.
- `CurseForgeClient.java`, `CurseForgeActivity.java`, `MainActivity.java`: added `CurseForgeClient.isConfigured()`, guarded all API methods, hid the CurseForge entry when no API key is configured, and added a disabled state message.
- Rebranded adaptive icon, legacy `mipmap-*` PNG icons, vector logo (`ic_vanta_logo`, `ic_vanta_logo_mono`), splash tile, notification/overlay logo references, `AboutActivity`, `SettingsActivity` GitHub/updater URLs (`Kyydiw/vanta-launcher`), `DownloadCreatorNotice`, User-Agent strings, backup folder name (`VantaLauncher/Backups`), `PlayAccountStore` keystore alias (`vanta_play_account`), `PackageEngine` error text, `PreloaderSignatureRulesManager` remote rules URL (`Kyydiw/vanta-launcher`), and strings across 70 locale XML files.
- Removed 320 unused Discord/Crashlytics/News string entries across 32 locale XML files and 5 orphaned drawables (`bg_news_category.xml`, `bg_news_important.xml`, `bg_news_unread_dot.xml`, `ic_discord.xml`, `ic_nav_news.xml`).
- `scripts/validate_release_content.py` & `.github/workflows/android.yml`: removed news validation and Discord/Firebase CI steps, built and verified `debug`, `beta`, and `release` (unsigned) APKs via `aapt2` and `BuildConfig` assertions, ran `:app:testDebugUnitTest`, and uploaded artifacts as `VantaLauncher-*`.
