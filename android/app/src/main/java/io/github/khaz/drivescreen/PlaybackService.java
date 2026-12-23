package io.github.khaz.drivescreen;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Playback and the entire queue survive activity/web-renderer suspension. */
@UnstableApi
public final class PlaybackService extends MediaSessionService {
    private MediaSession session;
    private ExoPlayer player;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final Runnable renewal = new Runnable() { @Override public void run() {
        if (player != null && player.getPlayWhenReady()) network.execute(() -> { try { AppApi.get(PlaybackService.this).renew(); } catch (Exception ignored) {} });
        handler.postDelayed(this, 15 * 60000);
    }};
    @Override public void onCreate() {
        super.onCreate();
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(() -> new DriveDataSource(this)).setLoadErrorHandlingPolicy(new androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(6)))
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                .setHandleAudioBecomingNoisy(true).build();
        player.setRepeatMode(Player.REPEAT_MODE_ALL);
        player.addListener(new Player.Listener() {
            @Override public void onMediaItemTransition(MediaItem item, int reason) { loadCover(item); }
            @Override public void onPlayerError(PlaybackException error) {
                Throwable cause = error;
                while (cause != null) {
                    if (cause instanceof AppApi.Failure && ((AppApi.Failure) cause).status == 404 && player.hasNextMediaItem()) {
                        player.seekToNextMediaItem(); player.prepare(); player.play(); return;
                    }
                    cause = cause.getCause();
                }
            }
        });
        PendingIntent openApp = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        session = new MediaSession.Builder(this, player).setSessionActivity(openApp).build();
        handler.postDelayed(renewal, 15 * 60000);
    }
    private void loadCover(MediaItem item) {
        if (item == null || item.mediaMetadata.artworkData != null || item.localConfiguration == null || !"drivescreen".equals(item.localConfiguration.uri.getScheme()) || !"audio/mpeg".equals(item.localConfiguration.mimeType) || !NativeRules.fileId(item.mediaId)) return;
        network.execute(() -> {
            try {
                byte[] image = AppApi.get(this).cover(item.mediaId); if (image == null) return;
                handler.post(() -> {
                    if (player == null || player.getCurrentMediaItem() == null || !item.mediaId.equals(player.getCurrentMediaItem().mediaId)) return;
                    MediaMetadata metadata = item.mediaMetadata.buildUpon().setArtworkData(image, MediaMetadata.PICTURE_TYPE_FRONT_COVER).build();
                    player.replaceMediaItem(player.getCurrentMediaItemIndex(), item.buildUpon().setMediaMetadata(metadata).build());
                });
            } catch (Exception ignored) { /* Missing optional artwork must not interrupt audio. */ }
        });
    }
    @Override public MediaSession onGetSession(MediaSession.ControllerInfo controller) {
        return getPackageName().equals(controller.getPackageName()) || controller.isTrusted() ? session : null;
    }
    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null); network.shutdownNow();
        if (session != null) { session.release(); session = null; }
        if (player != null) { player.release(); player = null; }
        super.onDestroy();
    }
}
