package io.github.khaz.drivescreen;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@UnstableApi
final class DriveDataSource implements DataSource {
    private final DataSource delegate;
    private final AppApi api;
    private final Context context;
    DriveDataSource(Context context) {
        this.context = context; api = AppApi.get(context);
        delegate = new DefaultDataSource.Factory(context, new DefaultHttpDataSource.Factory().setConnectTimeoutMs(15000).setReadTimeoutMs(20000).setUserAgent("DriveScreen/1.0 Android")).createDataSource();
    }
    @Override public long open(DataSpec spec) throws IOException {
        Uri uri = spec.uri;
        if (BuildConfig.DEBUG && "file".equals(uri.getScheme()) && new java.io.File(uri.getPath()).getCanonicalPath().startsWith(context.getCacheDir().getCanonicalPath() + java.io.File.separator)) return delegate.open(spec);
        if (!"drivescreen".equals(uri.getScheme()) || uri.getPath() == null) throw new IOException("지원하지 않는 재생 주소입니다.");
        String id = uri.getPath().replaceFirst("^/", "");
        if (!NativeRules.fileId(id)) throw new IOException("올바르지 않은 파일입니다.");
        for (int attempt = 0; attempt < 2; attempt++) {
            Map<String, String> headers = new HashMap<>(spec.httpRequestHeaders);
            headers.put("Authorization", "Bearer " + api.mediaToken(id, attempt > 0));
            DataSpec resolved = spec.buildUpon().setUri(NativeRules.mediaUrl(id)).setHttpRequestHeaders(headers).build();
            try { return delegate.open(resolved); }
            catch (HttpDataSource.InvalidResponseCodeException error) { delegate.close(); if (attempt == 0 && error.responseCode == 401) continue; throw error; }
        }
        throw new IOException("재생 연결을 열지 못했습니다.");
    }
    @Override public int read(byte[] buffer, int offset, int length) throws IOException { return delegate.read(buffer, offset, length); }
    @Override public Uri getUri() { return delegate.getUri(); }
    @Override public Map<String, List<String>> getResponseHeaders() { return delegate.getResponseHeaders(); }
    @Override public void addTransferListener(TransferListener listener) { delegate.addTransferListener(listener); }
    @Override public void close() throws IOException { delegate.close(); }
}
