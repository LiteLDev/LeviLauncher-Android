package com.microsoft.xal.androidjava;

import android.content.Context;
import android.content.pm.PackageManager;
import androidx.appcompat.app.AppCompatActivity;
import com.microsoft.applications.events.HttpClient;

import java.util.concurrent.Callable;

/**
 * @author <a href="https://github.com/RadiantByte">RadiantByte</a>
 */

public class XalInitTelemetry extends AppCompatActivity {
    private static volatile Callable<String> nativeLibraryPathProvider;

    public static void setNativeLibraryPathProvider(Callable<String> provider) {
        nativeLibraryPathProvider = provider;
    }

    static void initOneDS(Context context) throws PackageManager.NameNotFoundException {
        initOneDS();
        startHttpClient(context);
    }

    static void initOneDS() {
        Callable<String> provider = nativeLibraryPathProvider;
        if (provider == null) return;
        try {
            String path = provider.call();
            if (path != null) System.load(path);
        } catch (Exception | UnsatisfiedLinkError ignored) {
        }
    }

    static void startHttpClient(Context context) {
        try {
            new HttpClient(context);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}