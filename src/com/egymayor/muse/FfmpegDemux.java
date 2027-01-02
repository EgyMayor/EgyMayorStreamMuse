package com.egymayor.muse;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** FFmpeg avformat demux inside EgyMayor Player
 *  (Ahmed 2027-01-02 rebuild core, do as Shamel:
 *  mature index/range seek, all containers).
 *  Replaces own EBML MKV demux + extractor VOD
 *  path. Input = Java Range reader via AVIO:
 *  https/UA/referer/manual redirects in Java,
 *  one connection, seek = Range reopen at cue/
 *  index position chosen by avformat. Packets
 *  feed existing queues/clock: HW MediaCodec
 *  first, platform SW, FFmpeg audio/SW fallback,
 *  audio-master drift realign/slew. Live TS/HLS/
 *  DASH keep proxy+TS demux (LATM/one-connection
 *  proven); Quran direct extractor kept. */
final class FfmpegDemux {
    static final class Track {
        int idx, type; // avformat: 0 video 1 audio 3 sub
        String codec = "", lang = "";
        int width, height, sampleRate, channels;
        boolean def;
        byte[] extradata;
        String mime = "";
        int nalLenSize;
        byte[] csd0, csd1;
    }

    /** AVIO reader: native calls read/seek/size. */
    static final class Reader {
        private final String url, ua, referer;
        private HttpURLConnection conn;
        private InputStream in;
        private long pos, size = -1;
        private String finalUrl;
        volatile boolean closed;
        // v237 read-ahead: AVIO reads were one
        // socket read + one alloc each, and every
        // index seek reopened HTTP. 512KB buffer
        // serves in-buffer seeks, forward hops
        // skip-read on the same connection.
        private final byte[] buf =
                new byte[512 * 1024];
        private long bufStart = -1;
        private int bufLen;

        Reader(String url, String ua, String referer,
                String finalHint) {
            this(url, ua, referer, finalHint, -1);
        }
        Reader(String url, String ua, String referer,
                String finalHint, long sizeHint) {
            this.url = url;
            this.ua = ua;
            this.referer = referer;
            this.finalUrl = finalHint != null
                    && !finalHint.isEmpty()
                    ? finalHint : url;
            if (sizeHint > 0) size = sizeHint;
        }
        String finalUrl() { return finalUrl; }
        public long size() { return size; }

        private void openAt(long p) throws IOException {
            closeConn();
            pos = p;
            bufStart = -1; bufLen = 0;
            URL cur = new URL(finalUrl);
            int code = -1;
            for (int hop = 0; ; hop++) {
                conn = (HttpURLConnection)
                        cur.openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(20000);
                conn.setInstanceFollowRedirects(false);
                if (ua != null && !ua.isEmpty())
                    conn.setRequestProperty(
                            "User-Agent", ua);
                if (referer != null
                        && !referer.isEmpty())
                    conn.setRequestProperty(
                            "Referer", referer);
                // Range over gzip is broken/slow;
                // identity keeps byte offsets true.
                conn.setRequestProperty(
                        "Accept-Encoding", "identity");
                if (p > 0) conn.setRequestProperty(
                        "Range", "bytes=" + p + "-");
                code = conn.getResponseCode();
                if (code != 301 && code != 302
                        && code != 303 && code != 307
                        && code != 308) break;
                String loc = conn.getHeaderField(
                        "Location");
                conn.disconnect(); conn = null;
                if (loc == null || hop >= 5 || closed)
                    throw new IOException(
                            "HTTP " + code);
                cur = new URL(cur, loc);
            }
            finalUrl = cur.toString();
            if (code >= 400)
                throw new IOException("HTTP " + code);
            long len = conn.getContentLengthLong();
            if (len > 0) {
                String cr = conn.getHeaderField(
                        "Content-Range");
                if (code == 206 && cr != null) {
                    int sl = cr.lastIndexOf('/');
                    if (sl >= 0) try {
                        size = Long.parseLong(
                                cr.substring(sl + 1)
                                        .trim());
                    } catch (Throwable ignored) { }
                } else if (p == 0) size = len;
            }
            in = conn.getInputStream();
            if (p > 0 && code == 200) {
                long left = p;
                byte[] skip = new byte[65536];
                while (left > 0) {
                    int n = in.read(skip, 0,
                            (int) Math.min(skip.length,
                                    left));
                    if (n < 0)
                        throw new IOException("eof");
                    left -= n;
                }
            }
        }
        public int read(ByteBuffer bb, int want) {
            if (closed) return -2;
            try {
                if (bufStart >= 0 && pos >= bufStart
                        && pos < bufStart + bufLen) {
                    int off = (int) (pos - bufStart);
                    int n = Math.min(want,
                            bufLen - off);
                    bb.put(buf, off, n);
                    pos += n;
                    return n;
                }
                if (in == null) openAt(pos);
                bufStart = pos;
                bufLen = in.read(buf, 0, buf.length);
                if (bufLen < 0) {
                    bufStart = -1; bufLen = 0;
                    return -1;
                }
                int n = Math.min(want, bufLen);
                bb.put(buf, 0, n);
                pos += n;
                return n;
            } catch (Throwable t) {
                return -2;
            }
        }
        private void skipForward(long target)
                throws IOException {
            while (pos < target) {
                if (bufStart >= 0 && pos >= bufStart
                        && pos < bufStart + bufLen) {
                    long avail = bufStart + bufLen
                            - pos;
                    pos += Math.min(avail,
                            target - pos);
                    continue;
                }
                if (in == null) openAt(pos);
                bufStart = pos;
                bufLen = in.read(buf, 0, buf.length);
                if (bufLen < 0)
                    throw new IOException("eof");
            }
        }
        public long seek(long offset, int whence) {
            if (closed) return -1;
            long target;
            if (whence == 0) target = offset;
            else if (whence == 1) target = pos + offset;
            else if (whence == 2) {
                if (size < 0) return -1;
                target = size + offset;
            } else return -1;
            if (target < 0) return -1;
            if (target == pos && in != null)
                return pos;
            try {
                int act = StartLogic.readerSeekAction(
                        pos, target,
                        bufStart < 0 ? -1 : bufStart,
                        bufStart < 0 ? -1
                                : bufStart + bufLen,
                        in != null);
                if (act == 0) {
                    pos = target;
                    return pos;
                }
                if (act == 1) {
                    skipForward(target);
                    return pos;
                }
                openAt(target);
                return pos;
            } catch (Throwable t) {
                return -1;
            }
        }
        private void closeConn() {
            if (in != null) try { in.close(); }
                    catch (Throwable ignored) { }
            if (conn != null) conn.disconnect();
            in = null; conn = null;
            bufStart = -1; bufLen = 0;
        }
        void close() {
            closed = true;
            closeConn();
        }
    }

    private long ctx;
    private final Reader reader;
    private final ByteBuffer pktBuf =
            ByteBuffer.allocateDirect(4 * 1024 * 1024);

    private FfmpegDemux(Reader r, long ctx) {
        reader = r;
        this.ctx = ctx;
    }

    private static boolean libLoaded;
    private static boolean loadLib() {
        if (libLoaded) return true;
        try {
            System.loadLibrary("ffmpegJNI");
            libLoaded = true;
        } catch (Throwable t) {
            libLoaded = false;
        }
        return libLoaded;
    }
    static FfmpegDemux open(String url, String ua,
            String referer, String finalHint)
            throws IOException {
        return open(url, ua, referer, finalHint,
                false, -1);
    }
    // v237 fast seek reopen: same item already
    // probed once, skip find_stream_info +
    // 1MB/2s probe (extra Range opens) and
    // reuse final URL + file size.
    static FfmpegDemux open(String url, String ua,
            String referer, String finalHint,
            boolean fast, long sizeHint)
            throws IOException {
        if (!loadLib())
            throw new IOException("ffmpeg unavailable");
        Reader r = new Reader(url, ua, referer,
                finalHint, sizeHint);
        long ctx = nativeOpen(r, fast);
        if (ctx == 0) {
            r.close();
            throw new IOException("avformat open failed");
        }
        return new FfmpegDemux(r, ctx);
    }
    Reader reader() { return reader; }
    // v237 fast-open guard: header-only tracks
    // must carry size/rate or reopen slow.
    static boolean tracksComplete(
            java.util.List<Track> ts) {
        boolean any = false;
        for (Track t : ts) {
            if (t.mime.isEmpty()) continue;
            any = true;
            if (t.type == 0 && (t.width <= 0
                    || t.height <= 0)) return false;
            if (t.type == 1 && t.sampleRate <= 0)
                return false;
        }
        return any;
    }
    long durationMs() {
        return ctx == 0 ? 0 : nativeDurationMs(ctx);
    }
    boolean seek(long ms) {
        return ctx != 0 && nativeSeek(ctx, ms);
    }
    /** Packet into pktBuf; size, -1 EOF, -2 error,
     *  -3 too large. */
    int readPacket() {
        if (ctx == 0) return -2;
        pktBuf.clear();
        int n = nativeRead(ctx, pktBuf);
        if (n > 0) {
            pktBuf.position(0);
            pktBuf.limit(n);
        }
        return n;
    }
    byte[] packetBytes(int n) {
        byte[] b = new byte[n];
        pktBuf.get(b, 0, n);
        return b;
    }
    long ptsUs() { return nativePtsUs(ctx); }
    int stream() { return nativeStream(ctx); }
    boolean key() { return nativeKey(ctx); }
    void abort() {
        if (ctx != 0) nativeAbort(ctx);
        reader.close();
    }
    void close() {
        if (ctx != 0) {
            nativeClose(ctx);
            ctx = 0;
        }
        reader.close();
    }

    private List<Track> tracksCache;
    List<Track> tracks() {
        if (tracksCache != null) return tracksCache;
        List<Track> out = new ArrayList<>();
        if (ctx == 0) return out;
        String raw = nativeTracks(ctx);
        if (raw == null) return out;
        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            String[] f = line.split("\\|", -1);
            if (f.length < 10) continue;
            Track t = new Track();
            try {
                t.idx = Integer.parseInt(f[0]);
                t.type = Integer.parseInt(f[1]);
                t.codec = f[2];
                t.width = Integer.parseInt(f[3]);
                t.height = Integer.parseInt(f[4]);
                t.sampleRate = Integer.parseInt(f[5]);
                t.channels = Integer.parseInt(f[6]);
                t.lang = f[7];
                t.def = "1".equals(f[8]);
            } catch (Throwable ignored) { continue; }
            t.extradata = nativeExtradata(ctx, t.idx);
            mapCodec(t);
            out.add(t);
        }
        tracksCache = out;
        return out;
    }

    /** avformat codec name -> Android mime + csd.
     *  H264/HEVC extradata avcC/hvcC: csd-0 as-is
     *  (MediaCodec accepts), nalLenSize from box;
     *  packets length-prefixed converted in engine
     *  same as own MKV demux did. AAC extradata
     *  ASC = csd-0. MPEG4/VP9/AV1 extradata csd-0. */
    static void mapCodec(Track t) {
        String c = t.codec.toLowerCase(Locale.US);
        if (t.type == 0) {
            if (c.equals("h264")) {
                t.mime = "video/avc";
                t.csd0 = t.extradata;
                if (t.extradata != null
                        && t.extradata.length > 4
                        && t.extradata[0] == 1)
                    t.nalLenSize =
                            (t.extradata[4] & 3) + 1;
                else t.nalLenSize = 4;
            } else if (c.equals("hevc")) {
                t.mime = "video/hevc";
                t.csd0 = t.extradata;
                if (t.extradata != null
                        && t.extradata.length > 21)
                    t.nalLenSize =
                            (t.extradata[21] & 3) + 1;
                else t.nalLenSize = 4;
            } else if (c.equals("vp9")) {
                t.mime = "video/x-vnd.on2.vp9";
                t.csd0 = t.extradata;
            } else if (c.equals("vp8")) {
                t.mime = "video/x-vnd.on2.vp8";
            } else if (c.equals("av1")) {
                t.mime = "video/av01";
                t.csd0 = t.extradata;
            } else if (c.equals("mpeg4")) {
                t.mime = "video/mp4v-es";
                t.csd0 = t.extradata;
            } else if (c.equals("mpeg2video")
                    || c.equals("mpeg1video")) {
                t.mime = "video/mpeg2";
            } else if (c.equals("vc1")
                    || c.equals("wmv3")) {
                t.mime = "video/wvc1";
                t.csd0 = t.extradata;
            } else if (c.equals("mjpeg")) {
                t.mime = "video/mjpeg";
            }
        } else if (t.type == 1) {
            if (c.equals("aac")) {
                t.mime = "audio/mp4a-latm";
                t.csd0 = t.extradata;
            } else if (c.equals("ac3")) {
                t.mime = "audio/ac3";
            } else if (c.equals("eac3")) {
                t.mime = "audio/eac3";
            } else if (c.equals("dts")) {
                t.mime = "audio/vnd.dts";
            } else if (c.equals("truehd")) {
                t.mime = "audio/true-hd";
            } else if (c.equals("mp3")) {
                t.mime = "audio/mpeg";
            } else if (c.equals("mp2")
                    || c.equals("mp1")) {
                t.mime = "audio/mpeg-L2";
            } else if (c.equals("opus")) {
                t.mime = "audio/opus";
                t.csd0 = t.extradata;
            } else if (c.equals("vorbis")) {
                t.mime = "audio/vorbis";
                t.csd0 = t.extradata;
            } else if (c.equals("flac")) {
                t.mime = "audio/flac";
                t.csd0 = t.extradata;
            } else if (c.equals("alac")) {
                t.mime = "audio/alac";
                t.csd0 = t.extradata;
            }
        } else if (t.type == 3) {
            t.mime = "text/plain";
        }
    }

    /** Length-prefixed NALs -> Annex-B (HW feed). */
    static byte[] convertSample(Track t, byte[] data) {
        if (t == null || t.nalLenSize <= 0
                || data == null)
            return data;
        int n = t.nalLenSize;
        // Already Annex-B?
        if (data.length > 4 && data[0] == 0
                && data[1] == 0
                && (data[2] == 1
                        || (data[2] == 0
                                && data[3] == 1)))
            return data;
        java.io.ByteArrayOutputStream out =
                new java.io.ByteArrayOutputStream(
                        data.length + 64);
        int p = 0;
        while (p + n <= data.length) {
            long len = 0;
            for (int i = 0; i < n; i++)
                len = (len << 8)
                        | (data[p + i] & 0xff);
            p += n;
            if (len <= 0 || p + len > data.length)
                break;
            out.write(0); out.write(0);
            out.write(0); out.write(1);
            out.write(data, p, (int) len);
            p += (int) len;
        }
        return out.size() > 0 ? out.toByteArray()
                : data;
    }

    static String normLang(String l) {
        if (l == null) return "";
        String x = l.trim().toLowerCase(Locale.US);
        if (x.length() > 2) {
            String three = x.substring(0, 3);
            if (three.equals("ara")) return "ar";
            if (three.equals("eng")) return "en";
            if (three.equals("fra")
                    || three.equals("fre")) return "fr";
            if (three.equals("tur")) return "tr";
            if (three.equals("hin")) return "hi";
            if (three.equals("urd")) return "ur";
            if (three.equals("spa")) return "es";
            if (three.equals("deu")
                    || three.equals("ger")) return "de";
            if (three.equals("ita")) return "it";
            if (three.equals("rus")) return "ru";
            if (three.equals("fas")
                    || three.equals("per")) return "fa";
        }
        return x.length() >= 2 ? x.substring(0, 2) : x;
    }
    static int trackScore(String lang, boolean def,
            int channels, String pref) {
        int score = channels;
        if (def) score += 100;
        if (pref != null && !pref.isEmpty()
                && normLang(lang).equals(
                        normLang(pref)))
            score += 10000;
        return score;
    }
    static int passthroughEncoding(String mime) {
        if (mime == null) return 0;
        String m = mime.toLowerCase(Locale.US);
        if (m.equals("audio/ac3")) return 5;
        if (m.equals("audio/eac3")) return 6;
        if (m.equals("audio/vnd.dts")
                || m.equals("audio/dts")) return 7;
        if (m.equals("audio/vnd.dts.hd")) return 8;
        if (m.equals("audio/true-hd")) return 14;
        return 0;
    }

    private static native long nativeOpen(Reader r,
            boolean fast);
    private static native String nativeTracks(long ctx);
    private static native byte[] nativeExtradata(
            long ctx, int idx);
    private static native long nativeDurationMs(
            long ctx);
    private static native boolean nativeSeek(
            long ctx, long ms);
    private static native int nativeRead(
            long ctx, ByteBuffer out);
    private static native long nativePtsUs(long ctx);
    private static native int nativeStream(long ctx);
    private static native boolean nativeKey(long ctx);
    private static native void nativeAbort(long ctx);
    private static native void nativeClose(long ctx);
}
