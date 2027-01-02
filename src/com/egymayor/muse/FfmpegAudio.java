package com.egymayor.muse;

import com.google.android.exoplayer2.ext.ffmpeg
        .FfmpegAudioDecoder;
import com.google.android.exoplayer2.ext.ffmpeg
        .FfmpegLibrary;
import java.nio.ByteBuffer;
import java.util.Locale;

/** FFmpeg audio decoders inside EgyMayor Player
 *  (Ahmed 2027-01-02: add FFmpeg decoders, play
 *  everything, no hardware dependency for audio).
 *  libffmpegJNI.so = FFmpeg 6.0, audio decoders only:
 *  aac ac3 eac3 dca(DTS) truehd mlp mp3 mp2 mp1
 *  vorbis opus flac alac amrnb amrwb pcm_mulaw
 *  pcm_alaw. Encoded sample in, PCM16 out, fed to
 *  the existing AudioTrack clock/sync/normalize/
 *  Boost/speed/downmix in EgyMayorEngine.writePcm.
 *  Load failure is honest: available() false and the
 *  engine falls back to platform/passthrough. */
final class FfmpegAudio {
    private FfmpegAudioDecoder decoder;
    private String codecName = "";
    private boolean failed;
    private int lastRc;
    int lastRc() { return lastRc; }

    static boolean available() {
        return FfmpegLibrary.isAvailable();
    }
    static String loadError() {
        return FfmpegLibrary.loadError();
    }
    String codecName() { return codecName; }

    /** FFmpeg decoder name for a mime, "" if none. */
    static String codecForMime(String mime) {
        if (mime == null) return "";
        String m = mime.trim().toLowerCase(Locale.US);
        if (m.equals("audio/ac3")
                || m.equals("audio/vnd.dolby.ac3"))
            return "ac3";
        if (m.equals("audio/eac3")
                || m.equals("audio/eac3-joc")
                || m.equals("audio/vnd.dolby.eac3")
                || m.equals("audio/ec3"))
            return "eac3";
        if (m.startsWith("audio/vnd.dts")
                || m.equals("audio/dts"))
            return "dca";
        if (m.equals("audio/true-hd")
                || m.equals("audio/vnd.dolby.mlp")
                || m.equals("audio/mlp"))
            return "truehd";
        if (m.equals("audio/mp4a-latm")
                || m.equals("audio/aac")
                || m.equals("audio/aacp")
                || m.equals("audio/x-aac"))
            return "aac";
        if (m.equals("audio/mpeg")
                || m.equals("audio/mp3"))
            return "mp3";
        if (m.equals("audio/mpeg-l2")
                || m.equals("audio/mp2")
                || m.equals("audio/x-mp2"))
            return "mp2";
        if (m.equals("audio/mpeg-l1")
                || m.equals("audio/mp1"))
            return "mp1";
        if (m.equals("audio/vorbis")
                || m.equals("audio/x-vorbis"))
            return "vorbis";
        if (m.equals("audio/opus")
                || m.equals("audio/x-opus"))
            return "opus";
        if (m.equals("audio/flac")
                || m.equals("audio/x-flac"))
            return "flac";
        if (m.equals("audio/alac")
                || m.equals("audio/x-alac"))
            return "alac";
        if (m.equals("audio/amr")
                || m.equals("audio/amr-nb"))
            return "amrnb";
        if (m.equals("audio/amr-wb"))
            return "amrwb";
        if (m.equals("audio/g711-mlaw")
                || m.equals("audio/pcm-mulaw"))
            return "pcm_mulaw";
        if (m.equals("audio/g711-alaw")
                || m.equals("audio/pcm-alaw"))
            return "pcm_alaw";
        return "";
    }

    /** Prefer FFmpeg first for codecs boxes often
     *  claim but play silent (AC3/EAC3/DTS/TrueHD)
     *  and codecs with no platform decoder at all.
     *  AAC/MP3 stay platform first (already sound,
     *  lower CPU); silent rescue switches them. */
    static boolean preferFirst(String mime) {
        String c = codecForMime(mime);
        return c.equals("ac3") || c.equals("eac3")
                || c.equals("dca") || c.equals("truehd")
                || c.equals("mp2") || c.equals("mp1")
                || c.equals("vorbis") || c.equals("opus")
                || c.equals("flac") || c.equals("alac")
                || c.equals("amrnb") || c.equals("amrwb");
    }

    boolean init(String mime, byte[] extra,
            int rawRate, int rawChannels) {
        String name = codecForMime(mime);
        if (name.isEmpty() || !available()
                || !FfmpegLibrary.hasDecoder(name))
            return false;
        decoder = new FfmpegAudioDecoder();
        if (!decoder.init(name, extra, rawRate,
                rawChannels)) {
            decoder = null;
            return false;
        }
        codecName = "FFmpeg " + name.toUpperCase(
                Locale.US);
        return true;
    }

    /** Decode one sample; null = no PCM yet/error. */
    PlatformPcmDecoder.Pcm decode(byte[] data,
            long ptsUs) {
        if (decoder == null || failed) return null;
        int n;
        try {
            n = decoder.decode(data, 0, data.length);
        } catch (Throwable t) {
            failed = true;
            lastRc = -99;
            return null;
        }
        lastRc = n;
        if (n <= 0) return null;
        int ch = decoder.channelCount();
        int rate = decoder.sampleRate();
        if (ch <= 0 || rate <= 0) return null;
        ByteBuffer out = decoder.output();
        byte[] pcm = new byte[n];
        out.position(0);
        out.get(pcm, 0, n);
        return new PlatformPcmDecoder.Pcm(pcm, rate,
                ch, ptsUs);
    }

    void release() {
        if (decoder != null) decoder.release();
        decoder = null;
    }
}
