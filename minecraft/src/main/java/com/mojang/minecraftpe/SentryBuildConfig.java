package com.mojang.minecraftpe;

import java.util.Objects;

public final class SentryBuildConfig {
    public final String mRelease;
    public final String mDistribution;
    public final String mEnvironment;
    public final String mPlatform;
    public final String mGameVersion;
    public final boolean mDebug;

    public SentryBuildConfig(
            String release,
            String distribution,
            String environment,
            String platform,
            String gameVersion,
            boolean debug
    ) {
        mRelease = Objects.requireNonNull(release, "release");
        mDistribution = distribution;
        mEnvironment = Objects.requireNonNull(environment, "environment");
        mPlatform = Objects.requireNonNull(platform, "platform");
        mGameVersion = Objects.requireNonNull(gameVersion, "gameVersion");
        mDebug = debug;
    }

    public String getRelease() {
        return mRelease;
    }

    public String getDistribution() {
        return mDistribution;
    }

    public String getEnvironment() {
        return mEnvironment;
    }

    public String getPlatform() {
        return mPlatform;
    }

    public String getGameVersion() {
        return mGameVersion;
    }

    public boolean isDebug() {
        return mDebug;
    }
}
