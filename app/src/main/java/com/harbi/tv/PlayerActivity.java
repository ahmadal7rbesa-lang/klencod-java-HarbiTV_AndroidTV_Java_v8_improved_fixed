package com.harbi.tv;

import android.annotation.SuppressLint;
import android.net.Uri;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import com.harbi.tv.network.LibraryManager;
import java.util.HashMap;
import java.util.Map;

public class PlayerActivity extends AppCompatActivity {

    private ExoPlayer player;
    private PlayerView playerView;
    private WebView webView;
    private TextView txtPlayerStatus;
    private LibraryManager libraryManager;
    private String streamUrl;
    private String streamReferer;
    private String streamUa;
    private String playbackKey;
    private boolean isWebEmbed = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_player);

        playerView = findViewById(R.id.player_view);
        txtPlayerStatus = findViewById(R.id.txt_player_status);
        libraryManager = new LibraryManager(this);

        streamUrl = getIntent().getStringExtra("stream_url");
        streamReferer = getIntent().getStringExtra("stream_referer");
        streamUa = getIntent().getStringExtra("stream_ua");
        playbackKey = getIntent().getStringExtra("playback_key");
        if (playbackKey == null) playbackKey = "default";

        if (streamUrl == null || streamUrl.isEmpty()) {
            finish();
            return;
        }

        if (streamUrl.contains("/embed/")) {
            isWebEmbed = true;
            setupWebEmbedPlayer();
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebEmbedPlayer() {
        playerView.setVisibility(View.GONE);
        txtPlayerStatus.setVisibility(View.VISIBLE);
        txtPlayerStatus.setText("جاري تحميل مشغل السيرفر السحابي...");

        webView = new WebView(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        );
        ViewGroup root = (ViewGroup) playerView.getParent();
        root.addView(webView, 0, lp);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUserAgentString("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/122.0.0.0 Safari/537.36");

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String host = request.getUrl().getHost();
                if (host != null && (host.contains("vidsrc") || host.contains("cloudnestra") || host.contains("embed"))) {
                    return false;
                }
                // حظر النوافذ المنبثقة والإعلانات الخارجية
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                txtPlayerStatus.setVisibility(View.GONE);
            }
        });

        webView.loadUrl(streamUrl);
    }

    @OptIn(markerClass = UnstableApi.class)
    private void initializePlayer() {
        if (isWebEmbed || player != null) return;

        txtPlayerStatus.setVisibility(View.VISIBLE);
        txtPlayerStatus.setText("جاري الاتصال بالسيرفر وتشغيل الفيديو...");

        String ua = (streamUa != null && !streamUa.isEmpty())
                ? streamUa
                : "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/122.0.0.0 Safari/537.36";

        Map<String, String> headers = new HashMap<>();
        if (streamReferer != null && !streamReferer.isEmpty()) {
            headers.put("Referer", streamReferer);
        }

        DefaultHttpDataSource.Factory httpDataSourceFactory = new DefaultHttpDataSource.Factory()
                .setUserAgent(ua)
                .setDefaultRequestProperties(headers)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(15000);

        player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(httpDataSourceFactory))
                .build();

        playerView.setPlayer(player);

        player.addListener(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_READY) {
                    txtPlayerStatus.setVisibility(View.GONE);
                } else if (playbackState == Player.STATE_BUFFERING) {
                    txtPlayerStatus.setVisibility(View.VISIBLE);
                    txtPlayerStatus.setText("جاري التحميل...");
                }
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                txtPlayerStatus.setVisibility(View.VISIBLE);
                txtPlayerStatus.setText("تعذر تشغيل هذا السيرفر، جرب سيرفراً آخر من القائمة.\n("
                        + error.getErrorCodeName() + ")");
            }
        });

        MediaItem mediaItem = MediaItem.fromUri(Uri.parse(streamUrl));
        player.setMediaItem(mediaItem);

        long savedPos = libraryManager.getPlaybackPosition(playbackKey);
        if (savedPos > 0) {
            player.seekTo(savedPos);
        }

        player.prepare();
        player.play();
    }

    private void releasePlayer() {
        if (player != null) {
            long pos = player.getCurrentPosition();
            long dur = player.getDuration();
            if (dur > 0 && pos >= dur - 30000) {
                libraryManager.savePlaybackPosition(playbackKey, 0L);
            } else {
                libraryManager.savePlaybackPosition(playbackKey, pos);
            }
            player.release();
            player = null;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        initializePlayer();
    }

    @Override
    protected void onStop() {
        super.onStop();
        releasePlayer();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (player != null && event.getAction() == KeyEvent.ACTION_DOWN && !playerView.isControllerFullyVisible()) {
            int keyCode = event.getKeyCode();
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                player.seekTo(player.getCurrentPosition() + 15000);
                return true;
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                player.seekTo(Math.max(0, player.getCurrentPosition() - 15000));
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }
}
