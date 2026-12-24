# Changes from LeviLaunchroid

Base commit: `b2be0e4bf9c44631a24d595f4c900ffed12e637c` (`LiteLDev/LeviLaunchroid`)
Branch: `vanta/main`

## Fase 0 - Baseline
- Added `NOTICE` and `CHANGES.md` (Apache 2.0 fork attribution and licensing notes).
- `app/build.gradle`:
  - Guarded `implementation files('libs/discord_partner_sdk.aar')` with file existence check because the private Discord SDK AAR is not present in the repository.
  - Gated Crashlytics `mappingFileUploadEnabled` and `nativeSymbolUploadEnabled` on having a non-placeholder `app/google-services.json`.
- `app/src/main/java/org/levimc/launcher/core/discord/DiscordPresence.java`:
  - Invoked `com.discord.socialsdk.DiscordSocialSdkInit.setEngineActivity(Activity)` via reflection so the codebase compiles without `discord_partner_sdk.aar` while keeping runtime behavior unchanged when the AAR is present.
- `.github/workflows/android.yml`:
  - Made the private Discord SDK download optional (skips with warning if Actions secrets/vars are not configured).
  - Enabled `assembleDebug`, `:app:testDebugUnitTest`, and Debug APK artifact upload when running with the CI-only placeholder `google-services.json` so arm64-v8a baseline APK can be built and tested on GitHub Actions.
