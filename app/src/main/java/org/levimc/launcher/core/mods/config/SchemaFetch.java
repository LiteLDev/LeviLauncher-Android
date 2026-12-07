package org.levimc.launcher.core.mods.config;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Gets the schemas that are https URLs: https only (a redirect to http is not followed), 15 s, at most 8 MB. */
public final class SchemaFetch {
    private SchemaFetch() {
    }

    public static SchemaSource.Fetch https(OkHttpClient base) {
        OkHttpClient client = base.newBuilder()
                .followRedirects(true)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .build();
        return url -> {
            HttpUrl parsed = HttpUrl.parse(url);
            if (parsed == null || !parsed.isHttps()) throw new IOException(url + " is not an https URL");
            try (Response r = client.newCall(new Request.Builder().url(parsed).build()).execute()) {
                if (!r.isSuccessful()) throw new IOException("HTTP " + r.code() + " from " + r.request().url());
                if (r.body() == null) throw new IOException("no body");
                return read(r.body().byteStream());
            }
        };
    }

    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > SchemaSource.MAX_SCHEMA_SIZE) throw new IOException("the schema is too large");
        }
        return out.toByteArray();
    }
}
