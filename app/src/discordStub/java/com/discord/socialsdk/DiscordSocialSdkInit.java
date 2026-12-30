package com.discord.socialsdk;

import android.app.Activity;

/**
 * Stand-in for the Discord Social SDK, compiled only when the real AAR is absent.
 *
 * The launcher uses exactly one type from that SDK, {@code DiscordSocialSdkInit},
 * and one method on it. Without the AAR the module does not compile at all, which
 * made a private download a requirement for building the project anywhere else.
 *
 * This class keeps the same package and signature so the source compiles unchanged.
 * The presence engine still fails at runtime, because the native bridge it needs is
 * not part of the SDK stub, and DiscordPresence already treats that as a normal
 * failure and stays quiet.
 *
 * app/build.gradle adds this directory to the main source set only when
 * libs/discord_partner_sdk.aar is missing, so a build with the real SDK never sees
 * this file and cannot end up with two classes of the same name.
 */
public final class DiscordSocialSdkInit {
    private DiscordSocialSdkInit() {
    }

    public static void setEngineActivity(Activity activity) {
        // No SDK present; nothing to bind the engine to.
    }
}
