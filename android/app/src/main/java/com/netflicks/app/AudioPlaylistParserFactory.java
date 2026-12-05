package com.netflicks.app;

import androidx.media3.common.StreamKey;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory;
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory;
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist;
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist;
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist;
import androidx.media3.exoplayer.upstream.ParsingLoadable;
import java.util.ArrayList;

/** Limit unavoidable muxed video traffic while keeping the available audio languages. */
@UnstableApi
final class AudioPlaylistParserFactory implements HlsPlaylistParserFactory {
    private final org.json.JSONObject cached;
    AudioPlaylistParserFactory(org.json.JSONObject cached) { this.cached = cached; }
    private final DefaultHlsPlaylistParserFactory delegate = new DefaultHlsPlaylistParserFactory();

    @Override public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser() {
        return filter(delegate.createPlaylistParser());
    }

    @Override public ParsingLoadable.Parser<HlsPlaylist> createPlaylistParser(
            HlsMultivariantPlaylist master, HlsMediaPlaylist previous) {
        return filter(delegate.createPlaylistParser(master, previous));
    }

    private ParsingLoadable.Parser<HlsPlaylist> filter(ParsingLoadable.Parser<HlsPlaylist> parser) {
        return (uri, input) -> {
            String content = cached == null ? "" : cached.optString(uri.toString());
            java.io.InputStream manifest = content.isEmpty() ? input : new java.io.ByteArrayInputStream(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            HlsPlaylist playlist = parser.parse(uri, manifest);
            if (!(playlist instanceof HlsMultivariantPlaylist master)) return playlist;
            HlsMultivariantPlaylist.Rendition audio = null;
            for (var rendition : master.audios) {
                if (rendition.url == null) continue;
                if (audio == null || (rendition.format.selectionFlags & androidx.media3.common.C.SELECTION_FLAG_DEFAULT) != 0) {
                    audio = rendition;
                }
            }
            if (audio != null) {
                // Selecting the rendition itself prevents loading the multiplexed variant wrapper.
                return HlsMultivariantPlaylist.createSingleVariantMultivariantPlaylist(audio.url.toString());
            }
            if (master.variants.size() < 2) return playlist;
            if (cached != null) {
                for (int i = 0; i < master.variants.size(); i++) {
                    String variant = master.variants.get(i).url.toString();
                    if (cached.has(variant)) return master.copy(java.util.List.of(new StreamKey(HlsMultivariantPlaylist.GROUP_INDEX_VARIANT, i)));
                }
            }
            int lowest = 0;
            int bitrate = Integer.MAX_VALUE;
            for (int i = 0; i < master.variants.size(); i++) {
                var format = master.variants.get(i).format;
                int candidate = format.averageBitrate > 0 ? format.averageBitrate : format.peakBitrate;
                if (candidate > 0 && candidate < bitrate) {
                    lowest = i;
                    bitrate = candidate;
                }
            }
            var keys = new ArrayList<StreamKey>();
            keys.add(new StreamKey(HlsMultivariantPlaylist.GROUP_INDEX_VARIANT, lowest));
            for (int i = 0; i < master.audios.size(); i++) {
                keys.add(new StreamKey(HlsMultivariantPlaylist.GROUP_INDEX_AUDIO, i));
            }
            return master.copy(keys);
        };
    }
}
