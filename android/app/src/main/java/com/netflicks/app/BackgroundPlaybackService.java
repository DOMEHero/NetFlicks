package com.netflicks.app;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import org.json.JSONObject;

/** Owns the only active media pipeline while the WebView is suspended. */
@UnstableApi
public final class BackgroundPlaybackService extends MediaSessionService {
    static final String START = "com.netflicks.app.BACKGROUND_AUDIO";
    static BackgroundPlaybackService active;
    private ExoPlayer player;
    private MediaSession session;
    private DefaultHttpDataSource.Factory http;
    private JSONObject state;
    private boolean returningToWeb;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable checkpoint = new Runnable() {
        @Override public void run() {
            save();
            if (player.getPlayWhenReady()) handler.postDelayed(this, 15000);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        active = this;
        android.app.NotificationManager notifications = getSystemService(android.app.NotificationManager.class);
        notifications.createNotificationChannel(new android.app.NotificationChannel(
                "netflicks_background", "Background audio", android.app.NotificationManager.IMPORTANCE_LOW));
        // A MediaSessionService can be created before its start command is delivered.  Promote it
        // here as well as in onStartCommand so Android never times out the foreground-service start.
        startForeground(1001, foregroundNotification("Preparing background audio…"));
        http = new DefaultHttpDataSource.Factory().setUserAgent("Mozilla/5.0 NetFlicks-Android")
                .setConnectTimeoutMs(10000).setReadTimeoutMs(15000);
        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(this).setDataSourceFactory(http))
                .setLoadControl(new DefaultLoadControl.Builder()
                        .setBufferDurationsMs(15000, 30000, 1000, 2000)
                        .setBackBuffer(0, false).build())
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_LOCAL).build();
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setForceLowestBitrate(true)
                .setAudioOffloadPreferences(new TrackSelectionParameters.AudioOffloadPreferences.Builder()
                        .setAudioOffloadMode(TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED).build())
                .build());
        player.addListener(new Player.Listener() {
            @Override public void onPlayWhenReadyChanged(boolean ready, int reason) {
                handler.removeCallbacks(checkpoint);
                save();
                if (ready) handler.postDelayed(checkpoint, 15000);
            }
            @Override public void onPlaybackStateChanged(int playbackState) { save(); }
        });
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, NetFlicksActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        session = new MediaSession.Builder(this, player).setSessionActivity(open).build();
        addSession(session);
    }

    @Override public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        if (intent != null && START.equals(intent.getAction())) {
            startForeground(1001, foregroundNotification("Loading background audio…"));
            try {
                state = new JSONObject(intent.getStringExtra("state"));
                Uri uri = Uri.parse(state.getString("url"));
                if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) throw new IllegalArgumentException();
                String page = state.optString("page");
                Uri site = Uri.parse(page);
                http.setUserAgent(state.optString("userAgent", "Mozilla/5.0 NetFlicks-Android"));
                http.setDefaultRequestProperties(java.util.Map.of("Referer", site.getScheme() + "://" + site.getEncodedAuthority() + "/"));
                MediaItem item = new MediaItem.Builder().setUri(uri)
                        .setMediaMetadata(new MediaMetadata.Builder().setTitle(state.optString("title"))
                                .setSubtitle(state.optString("episode")).build()).build();
                if (state.optBoolean("hls") || (uri.getPath() != null
                        && uri.getPath().toLowerCase(java.util.Locale.ROOT).endsWith(".m3u8"))) {
                    var media = new androidx.media3.exoplayer.hls.HlsMediaSource.Factory(http)
                            .setPlaylistParserFactory(new AudioPlaylistParserFactory(state.optJSONObject("playlists"))).createMediaSource(item);
                    player.setMediaSource(media, state.optLong("position"));
                } else player.setMediaItem(item, state.optLong("position"));
                player.setPlaybackSpeed((float) state.optDouble("speed", 1));
                player.prepare();
                player.play();
            } catch (Exception error) {
                android.util.Log.w("NetFlicksPlayback", "Could not start native playback", error);
                stopSelf();
            }
        }
        return super.onStartCommand(intent, flags, startId);
    }

    private android.app.Notification foregroundNotification(String text) {
        return new android.app.Notification.Builder(this, "netflicks_background")
                .setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("NetFlicks")
                .setContentText(text).setOngoing(true).build();
    }

    @Override public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) { return session; }

    JSONObject snapshot() {
        if (state == null) return null;
        if (player.getPlayerError() != null) return state;
        try {
            JSONObject snapshot = new JSONObject(state.toString());
            snapshot.remove("playlists");
            snapshot.put("position", player.getCurrentPosition());
            snapshot.put("playing", player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED
                    && player.getPlayerError() == null);
            snapshot.put("speed", player.getPlaybackParameters().speed);
            return snapshot;
        } catch (Exception ignored) { return state; }
    }

    private void save() {
        JSONObject snapshot = snapshot();
        if (!returningToWeb && snapshot != null) getSharedPreferences("background_audio", MODE_PRIVATE).edit()
                .putString("resume", snapshot.toString()).apply();
    }

    void releaseForWeb() {
        save();
        returningToWeb = true;
        player.pause();
        player.stop();
        stopSelf();
    }

    @Override public void onDestroy() {
        save();
        handler.removeCallbacksAndMessages(null);
        session.release();
        player.release();
        if (active == this) active = null;
        super.onDestroy();
    }
}
