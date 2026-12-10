package org.levimc.launcher.core.minecraft;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.util.Locale;

/**
 * Intents of Bedrock content (.mcpack, .mcaddon, .mcworld, .mctemplate) opened with the launcher, which installs it
 * into the instance through the package engine as a content package (FileHandler, ContentPackages).
 */
public final class MinecraftImportIntents {
    private MinecraftImportIntents() {}

    public static boolean isMinecraftResourceIntent(Context context, Intent intent) {
        if (intent == null) return false;

        Uri data = intent.getData();
        if (isMinecraftResourceUri(context, data)) {
            return true;
        }

        ClipData clipData = intent.getClipData();
        if (clipData == null) return false;

        for (int i = 0; i < clipData.getItemCount(); i++) {
            if (isMinecraftResourceUri(context, clipData.getItemAt(i).getUri())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMinecraftResourceUri(Context context, Uri uri) {
        if (uri == null) return false;
        return hasMinecraftResourceExtension(uri.getPath())
                || hasMinecraftResourceExtension(uri.getLastPathSegment())
                || hasMinecraftResourceExtension(resolveDisplayName(context, uri));
    }

    private static boolean hasMinecraftResourceExtension(String value) {
        if (value == null) return false;

        String lowerValue = value.toLowerCase(Locale.ROOT);
        return lowerValue.endsWith(".mcworld")
                || lowerValue.endsWith(".mcpack")
                || lowerValue.endsWith(".mcaddon")
                || lowerValue.endsWith(".mctemplate");
    }

    private static String resolveDisplayName(Context context, Uri uri) {
        if (context == null || uri == null) return null;

        try (Cursor cursor = context.getContentResolver()
                .query(uri, null, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) {
                return null;
            }

            int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
            if (nameIndex < 0) return null;

            return cursor.getString(nameIndex);
        } catch (Exception ignored) {
            return null;
        }
    }
}
