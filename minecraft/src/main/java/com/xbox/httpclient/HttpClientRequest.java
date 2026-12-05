package com.xbox.httpclient;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.ForwardingSource;
import okio.Okio;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.UnknownHostException;
import java.util.concurrent.TimeUnit;


public class HttpClientRequest {
    private static final byte[] NO_BODY = new byte[0];
    private static final OkHttpClient OK_CLIENT = new OkHttpClient.Builder().retryOnConnectionFailure(false).build();
    private final Context appContext;
    private Request.Builder requestBuilder = new Request.Builder();

    public HttpClientRequest(Context context) {
        appContext = context;
    }

    private native void OnRequestCompleted(long requestId, HttpClientResponse httpClientResponse);

    private native void OnRequestFailed(long requestId, String exceptionType, String stackTrace, String networkInfo, boolean isUnknownHost);

    static native void ReportProgress(long requestId, long bytesTransferred, long totalBytes, boolean upload);

    public void setHttpUrl(String url) {
        requestBuilder = requestBuilder.url(url);
    }

    public void setHttpMethodAndBody(String method, long callHandle, String contentType, long contentLength) {
        RequestBody requestBody;
        if (contentLength == 0) {
            requestBody = null;
            if (HttpPost.METHOD_NAME.equals(method) || HttpPut.METHOD_NAME.equals(method)) {
                MediaType mediaType = contentType != null ? MediaType.parse(contentType) : null;
                requestBody = RequestBody.create(NO_BODY, mediaType);
            }
        } else {
            requestBody = new HttpClientRequestBody(callHandle, contentType, contentLength);
        }
        requestBuilder.method(method, requestBody);
    }

    public void setHttpHeader(String name, String value) {
        requestBuilder = requestBuilder.addHeader(name, value);
    }

    public void doRequestAsync(long requestId) {
        enqueue(OK_CLIENT, requestBuilder.build(), requestId);
    }

    public void doRequestAsync(long requestId, long timeoutSeconds) {
        OkHttpClient.Builder client = OK_CLIENT.newBuilder().addNetworkInterceptor(chain -> {
            Response response = chain.proceed(chain.request());
            ResponseBody body = response.body();
            if (body == null) {
                return response;
            }
            return response.newBuilder().body(new DownloadProgressBody(body, requestId)).build();
        });
        if (timeoutSeconds >= 0) {
            long timeoutMillis = Math.min(TimeUnit.SECONDS.toMillis(timeoutSeconds), Integer.MAX_VALUE);
            client.connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
                    .writeTimeout(timeoutMillis, TimeUnit.MILLISECONDS);
        }

        Request request = requestBuilder.build();
        if (request.body() instanceof HttpClientRequestBody body) {
            request = request.newBuilder().method(request.method(), body.withProgress()).build();
        }
        enqueue(client.build(), request, requestId);
    }

    private void enqueue(OkHttpClient client, Request request, long requestId) {
        client.newCall(request).enqueue(new Callback() {
            @Override
            public void onFailure(@NotNull Call call, @NotNull IOException exception) {
                StringWriter stringWriter = new StringWriter();
                exception.printStackTrace(new PrintWriter(stringWriter));
                OnRequestFailed(
                        requestId,
                        exception.getClass().getCanonicalName(),
                        stringWriter.toString(),
                        GetAllNetworksInfo(),
                        exception instanceof UnknownHostException
                );
            }

            @Override
            public void onResponse(@NotNull Call call, @NotNull Response response) {
                OnRequestCompleted(requestId, new HttpClientResponse(requestId, response));
            }
        });
    }

    private static final class DownloadProgressBody extends ResponseBody {
        private final ResponseBody body;
        private final BufferedSource source;

        DownloadProgressBody(ResponseBody body, long requestId) {
            this.body = body;
            source = Okio.buffer(new ForwardingSource(body.source()) {
                private long bytesRead;

                @Override
                public long read(@NotNull Buffer sink, long byteCount) throws IOException {
                    long count = super.read(sink, byteCount);
                    if (count > 0) {
                        bytesRead += count;
                    }
                    ReportProgress(requestId, bytesRead, body.contentLength(), false);
                    return count;
                }
            });
        }

        @Override
        public MediaType contentType() {
            return body.contentType();
        }

        @Override
        public long contentLength() {
            return body.contentLength();
        }

        @Override
        public BufferedSource source() {
            return source;
        }
    }

    @NotNull
    private String GetAllNetworksInfo() {
        ConnectivityManager connectivityManager = (ConnectivityManager) appContext.getSystemService("connectivity");
        StringBuilder sb = new StringBuilder("Has default proxy: ");
        sb.append(connectivityManager.getDefaultProxy() != null)
                .append("\nHas active network: ")
                .append(connectivityManager.getActiveNetwork() != null)
                .append('\n');

        Network[] allNetworks = connectivityManager.getAllNetworks();
        for (int i = 0; i < allNetworks.length; i++) {
            if (i > 0) {
                sb.append("\n");
            }
            sb.append(NetworkObserver.NetworkDetails.getNetworkDetails(allNetworks[i], connectivityManager));
        }
        return sb.toString();
    }
}