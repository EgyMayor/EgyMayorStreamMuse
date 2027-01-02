package com.egymayor.muse;

import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Built-in local proxy (Ahmed 2027-01-01).
 *
 *  Android MediaPlayer ("Built-in") has no decoder,
 *  audio-renderer or buffer-size API. This proxy is
 *  the true construction: the app opens the upstream
 *  Live TS/HLS stream ONCE (one-connection accounts
 *  safe, same UA/Referer/form), banks it in a managed
 *  ring buffer (cushion / manual Buffer becomes real
 *  bytes, prebuffer + resume gates pace serving to
 *  MediaPlayer), optionally decodes AC3/EAC3/DTS/MP2
 *  audio with a platform MediaCodec decoder
 *  (where the device ships one) and re-encodes AAC (video packets untouched, same
 *  timestamps), and serves http://127.0.0.1 to the
 *  same Built-in MediaPlayer. Preview, fullscreen
 *  and Back share the one session because they share
 *  the one MediaPlayer; only a real stop/zap/switch
 *  closes it. VOD/Quran never use it (seek/resume).
 *
 *  Failure honesty: a dropped upstream (EOF, error,
 *  read timeout) first reconnects INSIDE the proxy
 *  -- same URL/UA/Referer, ring + localhost client +
 *  transform state kept, bounded (StartLogic
 *  backoff, ~20s outage window) -- so a network
 *  hiccup rides on the bank instead of erroring
 *  MediaPlayer and discarding it. Never before the
 *  first upstream media byte, though: 401/403/
 *  wrong form reaches the ladder at once. Only
 *  when reconnects are spent (or never allowed)
 *  does the localhost response end and the normal
 *  counted retry ladder decide, with
 *  upstreamReconnects + lastUpstreamHttpStatus
 *  exposed for Info/ladder. A new localhost client
 *  supersedes the old one (MediaPlayer
 *  reconnecting to the same session): the old
 *  socket is closed, only the newest generation
 *  ever drains the ring, and it serves at once
 *  from a non-empty ring with no prebuffer gate
 *  reapplied. The proxy never
 *  switches engine and never opens a second
 *  upstream beside a live one: the producer thread
 *  is the sole opener and disconnects the old
 *  connection before any reconnect; start() closes
 *  the previous session first. */
final class BuiltinProxy {
    private static volatile Session current;

    static Session current() { return current; }

    /** Dying preview producer still holding the one
     *  panel slot? Launch gate polls this (v227). */
    static boolean producerAlive() {
        Session s = current;
        return s != null && s.producerAlive();
    }

    static volatile String lastCloseState = "none";

    static synchronized Session start(String upstream,
            String ua, String referer, boolean hls,
            boolean transformAudio, int cushionMs,
            long bitrateBps, String key) {
        return startOffset(upstream, ua, referer, hls,
                transformAudio, cushionMs, bitrateBps,
                key, 0);
    }

    /** Live TS/HLS relay with VOD HLS start offset
     *  (EgyMayor Player seek = new session at offset;
     *  produceHls honours offsetMs for VOD playlists). */
    static synchronized Session startOffset(
            String upstream, String ua, String referer,
            boolean hls, boolean transformAudio,
            int cushionMs, long bitrateBps, String key,
            long offsetMs) {
        closeCurrent();
        Session s = new Session(upstream, ua, referer,
                hls, transformAudio, cushionMs, bitrateBps,
                key, StartLogic.REMUX_NONE, offsetMs, 0);
        current = s;
        s.begin();
        return s;
    }

    /** Remux session (VOD extractor demux or DASH
     *  MPD+fMP4): same ring/serve/transform, producer
     *  muxes TS from encoded samples instead of
     *  relaying a TS/HLS upstream. offsetMs = VOD
     *  resume/seek position the session starts at;
     *  maxHeight caps the DASH video rendition. */
    static synchronized Session startRemux(
            String upstream, String ua, String referer,
            int mode, boolean transformAudio,
            int cushionMs, long bitrateBps, String key,
            long offsetMs, int maxHeight) {
        closeCurrent();
        Session s = new Session(upstream, ua, referer,
                false, transformAudio, cushionMs,
                bitrateBps, key, mode, offsetMs,
                maxHeight);
        current = s;
        s.begin();
        return s;
    }

    static synchronized void closeCurrent() {
        Session s = current;
        current = null;
        if (s != null) s.close();
    }

    /** Handback guard: closing a stale preview must not
     *  kill the session the returned player is playing
     *  from (same key = same channel/session). */
    static synchronized void closeCurrentUnless(
            String key) {
        Session s = current;
        if (s != null && key != null
                && key.equals(s.key)) return;
        closeCurrent();
    }

    /** Close only if the current session is this
     *  key's: a stale callback for an old channel
     *  must never kill a newer channel's session. */
    static synchronized void closeCurrentIf(
            String key) {
        Session s = current;
        if (s != null && key != null
                && key.equals(s.key)) closeCurrent();
    }

    static final class Session {
        final String upstream;
        final String ua;
        final String referer;
        final boolean hls;
        final boolean transformAudio;
        /** StartLogic.REMUX_*; NONE = live TS/HLS relay. */
        final int mode;
        /** Requested VOD start offset (resume/seek). */
        final long offsetMs;
        final int maxHeight;
        /** Actual media position of the first sample
         *  muxed (keyframe at/before offsetMs); the
         *  player's absolute position is this plus its
         *  own TS position. Updated by the producer
         *  before the first byte is served. */
        volatile long startPosMs;
        /** Known media duration (extractor/MPD), 0 =
         *  unknown. MediaPlayer cannot report it for a
         *  localhost TS stream. */
        volatile long durationMs;
        /** Producer reached a clean end of media (not
         *  an upstream drop): completion is a true end. */
        volatile boolean endedCleanly;
        /** Remux muxed at least one sample: a failure
         *  after this is mid-media, not wrong-form. */
        volatile boolean remuxDelivered;
        volatile int cushionMs;
        volatile int capBytes;
        final long seedBitrateBps;
        final String key;
        volatile Socket clientSocket;
        volatile InputStream upstreamStream;
        volatile HttpURLConnection upstreamConn;
        volatile android.media.MediaExtractor extractor;
        volatile boolean closed;
        volatile String error = "";
        volatile String audioCodec = "";
        volatile boolean transformActive;
        /** Transform needed but PlatformPcmDecoder
         *  .available() was false on this box: codec
         *  label for honest Info ("" = none).
         *  Dropped = remux dropped the audio track;
         *  else original audio passes through. */
        volatile String transformMissingCodec = "";
        volatile boolean transformMissingDropped;
        /** Transform proof counters: frames fed to the
         *  platform decoder, AAC frames muxed out, and
         *  when the first frame was fed. Transform on +
         *  frames in + zero AAC out = silent track
         *  (MP2 fed to an audio/mpeg decoder that cannot
         *  decode Layer II: original dropped, PMT already
         *  rewritten to AAC, no sound -- Ahmed SW +
         *  Transform). Watchdog rescues to Platform. */
        volatile int transformFramesIn;
        volatile int transformAacFrames;
        volatile long transformFirstFrameAtMs;
        /** Peak PCM sample from the decoder: AAC frames
         *  muxed from all-zero PCM are still silence. */
        volatile int transformPcmPeak;
        volatile long upstreamBytes;
        volatile long upstreamOpenAtMs;
        volatile long startedAtMs;
        /** In-proxy reconnects this session (Info/log
         *  can show a hiccup was ridden, not hidden). */
        volatile int upstreamReconnects;
        /** HTTP status of the last upstream attempt
         *  (TS, HLS playlist or segment), 0/-1 = no
         *  valid HTTP response on that attempt
         *  (connect failure/timeout, or in flight).
         *  Reset per attempt so a stale 200 never
         *  masks a later 403; the final failure's
         *  status stays for Info/ladder. */
        volatile int lastUpstreamHttpStatus;
        private ServerSocket server;
        private Thread producer;
        private Thread acceptor;
        private volatile Thread serveThread;
        /** Newest localhost client generation; only
         *  this generation may take from the ring. */
        private volatile int clientGen;
        private final ArrayDeque<byte[]> ring =
                new ArrayDeque<>();
        private long ringBytes;
        /** Guarded by ring: sequence of the last chunk
         *  taken, so a superseded client requeues its
         *  untaken chunk only if no newer client has
         *  taken since (else requeue = out of order). */
        private long takeCounter;
        /** Producer thread only: bytes on the current
         *  upstream connection (reset per connection;
         *  survives the throw so callers can tell a
         *  0-byte failure from a partial segment). */
        private long streamBytes;
        /** Producer thread finished (dead or clean
         *  end). Tick watchdogs read this with
         *  upstreamBytes to fail a dead-before-first-
         *  byte attempt fast instead of waiting out
         *  the start timeout on a localhost EOF. */
        volatile boolean producerDone;
        /** A localhost client (MediaPlayer) connected:
         *  this session already spent its counted
         *  attempt. A producer-dead session that was
         *  served must never be reused by a retry --
         *  serve ends empty, no upstream is reopened,
         *  every same-material retry burns (all
         *  channels reconnecting, Ahmed v0.9.182).
         *  Pre-banked dead before any client still
         *  serves once so the failure ladders counted. */
        volatile boolean clientServed;

        boolean deadForReuse() {
            return producerDone && clientServed;
        }
        private boolean upstreamPaused;
        private final TsTransform transform;

        Session(String upstream, String ua,
                String referer, boolean hls,
                boolean transformAudio, int cushionMs,
                long bitrateBps, String key, int mode,
                long offsetMs, int maxHeight) {
            this.key = key == null ? "" : key;
            this.upstream = upstream;
            this.ua = ua == null ? "" : ua;
            this.referer = referer == null ? "" : referer;
            this.hls = hls;
            this.transformAudio = transformAudio;
            this.mode = mode;
            this.offsetMs = Math.max(0, offsetMs);
            this.startPosMs = this.offsetMs;
            this.maxHeight = maxHeight;
            this.cushionMs = Math.max(6000, cushionMs);
            this.capBytes = StartLogic
                    .builtinProxyByteCap(this.cushionMs,
                            bitrateBps);
            // Seed so prebuffer/ahead/pace work from
            // byte one; measured rate replaces it.
            this.seedBitrateBps = bitrateBps > 0
                    ? bitrateBps
                    : StartLogic.assumedBitrateForCushionMs(
                            this.cushionMs);
            this.transform = new TsTransform(this);
        }

        String localUrl() {
            return server == null ? ""
                    : "http://127.0.0.1:"
                            + server.getLocalPort()
                            + "/live.ts";
        }

        long ringBytes() {
            synchronized (ring) { return ringBytes; }
        }

        /** True stream (media) bitrate from TS PTS
         *  progression, set by the transform. The old
         *  lifetime cumulative download average was
         *  deflated by connect/hold/reconnect/backoff
         *  and by Transform itself: ahead was overstated
         *  (prebuffer/resume passed thin) and pace slept
         *  chunk-duration at the deflated rate, serving
         *  below playback rate while the ring grew --
         *  "buffer builds slowly" on screen. Burst
         *  download inflated it the other way. PTS rate
         *  is the media rate in both cases. Seed tier
         *  guess only until the first PTS span lands. */
        volatile long mediaBitrateBps;
        /** Video fps measured from PES PTS span by the
         *  transform, 0 until proven. AFR fallback only
         *  when the track format reports no fps. */
        volatile float measuredVideoFps;

        long bitrateBps() {
            long media = mediaBitrateBps;
            return media > 0 ? media : seedBitrateBps;
        }

        void setMediaBitrate(long bps) {
            if (bps < 100000 || bps > 100000000)
                return;
            long old = mediaBitrateBps;
            mediaBitrateBps = old > 0
                    ? (old + bps) / 2 : bps;
            // Cap follows the real rate: a low seed
            // pinned the bank near the 12MB floor on a
            // high-bitrate channel, cushion never built.
            // Cap never shrinks under the existing ring
            // (measured rate below seed halved the cap
            // and parked upstream, v0.9.184 photo).
            int cap = StartLogic.builtinProxyCapFloor(
                    StartLogic.builtinProxyByteCap(
                            cushionMs, mediaBitrateBps),
                    ringBytes());
            if (cap != capBytes) {
                capBytes = cap;
                synchronized (ring) {
                    ring.notifyAll();
                }
            }
        }

        /** Cushion grow/manual pick reaches the running
         *  session; cap resized from measured bitrate. */
        void setCushion(int ms) {
            cushionMs = Math.max(6000, ms);
            // Same cap floor: a cushion shrink drains
            // through serving pace, never by parking
            // the upstream reader under a full ring.
            capBytes = StartLogic.builtinProxyCapFloor(
                    StartLogic.builtinProxyByteCap(
                            cushionMs, bitrateBps()),
                    ringBytes());
            synchronized (ring) { ring.notifyAll(); }
        }

        long aheadMs() {
            return StartLogic.builtinProxyAheadMs(
                    ringBytes(), bitrateBps());
        }

        void begin() {
            startedAtMs = System.currentTimeMillis();
            try {
                server = new ServerSocket(0, 4,
                        java.net.InetAddress
                                .getByName("127.0.0.1"));
            } catch (Throwable t) {
                error = "proxy listen failed";
                closed = true;
                return;
            }
            producer = new Thread(() -> {
                // Beside SW video decode the transform
                // pump must not be the thread that loses
                // every scheduling round, or the bank
                // builds at decoder speed. More-favourable
                // only: not urgent, UI still wins.
                try {
                    android.os.Process
                            .setThreadPriority(
                                    android.os.Process
                                            .THREAD_PRIORITY_MORE_FAVORABLE);
                } catch (Throwable ignored) { }
                produce();
            }, "builtin-proxy-up");
            producer.setDaemon(true);
            producer.start();
            acceptor = new Thread(this::acceptLoop,
                    "builtin-proxy-serve");
            acceptor.setDaemon(true);
            acceptor.start();
        }

        void close() {
            closed = true;
            synchronized (ring) { ring.notifyAll(); }
            try {
                if (server != null) server.close();
            } catch (Throwable ignored) { }
            // Interrupt does not unblock socket reads:
            // close upstream + client so the one-
            // connection slot frees at once instead of
            // at the 15s read timeout, beside the next
            // session's upstream.
            try {
                if (upstreamStream != null)
                    upstreamStream.close();
            } catch (Throwable ignored) { }
            try {
                if (upstreamConn != null)
                    upstreamConn.disconnect();
            } catch (Throwable ignored) { }
            try {
                if (clientSocket != null)
                    clientSocket.close();
            } catch (Throwable ignored) { }
            // VOD remux extractor holds upstream too:
            // release frees slot at zap/seek/retry.
            try {
                if (extractor != null) extractor.release();
            } catch (Throwable ignored) { }
            transform.release();
            // closed is already true and ring waiters
            // were notified above, so a producer parked
            // in reconnect backoff wakes and stops at
            // once; interrupt covers pace/take waits.
            if (producer != null) producer.interrupt();
            if (acceptor != null) acceptor.interrupt();
            Thread st = serveThread;
            if (st != null) st.interrupt();
            // Waited close (v227): disconnect alone left
            // the producer thread (and panel slot) alive
            // beside fullscreen's new upstream; panel
            // refused it, in0 queue0. Bounded join, never
            // on the producer thread itself.
            long t0 = System.currentTimeMillis();
            if (producer != null
                    && producer != Thread.currentThread())
                try { producer.join(900); }
                catch (Throwable ignored) { }
            lastCloseState = "producerDead="
                    + !producerAlive()
                    + " closeWaitMs="
                    + (System.currentTimeMillis() - t0)
                    + " upstreamBytes=" + upstreamBytes
                    + " http=" + lastUpstreamHttpStatus;
        }

        boolean producerAlive() {
            return producer != null && producer.isAlive();
        }

        private static void closeQuiet(Socket s) {
            try {
                if (s != null) s.close();
            } catch (Throwable ignored) { }
        }

        // ---- ring buffer (managed cushion) ----

        /** Append transformed bytes; backpressure pauses
         *  the upstream read at the byte cap (the bank),
         *  resumes below 95% (short pauses). */
        void append(byte[] data, int off, int len) {
            if (len <= 0 || closed) return;
            byte[] chunk = new byte[len];
            System.arraycopy(data, off, chunk, 0, len);
            synchronized (ring) {
                while (!closed && StartLogic
                        .builtinProxyUpstreamPaused(
                                upstreamPaused, ringBytes,
                                capBytes)) {
                    upstreamPaused = true;
                    try { ring.wait(250); }
                    catch (InterruptedException e) {
                        return;
                    }
                }
                upstreamPaused = false;
                ring.addLast(chunk);
                ringBytes += len;
                ring.notifyAll();
            }
        }

        private byte[] take(boolean started,
                long[] drainedSince, int gen,
                long[] takenSeq) {
            synchronized (ring) {
                while (!closed && !producerDone
                        && gen == clientGen) {
                    long ahead = StartLogic
                            .builtinProxyAheadMs(ringBytes,
                                    bitrateBps());
                    if (!ring.isEmpty()) {
                        if (!started) {
                            long held = drainedSince[0] == 0
                                    ? 0
                                    : System.currentTimeMillis()
                                            - drainedSince[0];
                            // Fast start: prebuffer bank
                            // or held cap, never wait the
                            // whole cushion. No small-byte
                            // shortcut: 256KB is 0.1s at
                            // 1080p bitrate, a thin start
                            // that rebuffered at once.
                            if (StartLogic
                                        .builtinProxyServe(
                                                false, ahead,
                                                cushionMs,
                                                held))
                                break;
                        } else {
                            // Started client: serve as
                            // it arrives, NO resume gate
                            // (v0.9.188). Ring momentarily
                            // empty between upstream reads
                            // is normal realtime, not a
                            // drain; the old gate then
                            // held serving until a 0.5s
                            // bank / 1s held, quantizing
                            // delivery into burst-silence
                            // sawtooth: audio rode its
                            // buffer, 1080p video starved
                            // each gap -- slow video,
                            // sound ok, lagging/rebuffers
                            // 0 (Ahmed v0.9.187, ahead
                            // 0.4s). Banking is the
                            // prebuffer + 1.0x pace +
                            // player hold, never a second
                            // serve gate.
                            break;
                        }
                    } else if (started
                            && drainedSince[0] == 0) {
                        drainedSince[0] = System
                                .currentTimeMillis();
                    }
                    if (!started && drainedSince[0] == 0)
                        drainedSince[0] = System
                                .currentTimeMillis();
                    try { ring.wait(200); }
                    catch (InterruptedException e) {
                        return null;
                    }
                }
                // Superseded while waiting: never poll,
                // the newest client owns the ring.
                if (gen != clientGen || ring.isEmpty())
                    return null;
                byte[] chunk = ring.pollFirst();
                ringBytes -= chunk.length;
                takenSeq[0] = ++takeCounter;
                if (!ring.isEmpty())
                    drainedSince[0] = 0;
                ring.notifyAll();
                return chunk;
            }
        }

        /** A chunk taken but not (fully) written --
         *  superseded or client died -- goes back to
         *  the ring head for the next client, but only
         *  if no chunk was taken after it; otherwise
         *  it would arrive out of order and a small
         *  gap (TS resync/PAT) is the lesser harm. */
        private void requeue(byte[] chunk, long seq) {
            synchronized (ring) {
                if (closed || takeCounter != seq) return;
                ring.addFirst(chunk);
                ringBytes += chunk.length;
                ring.notifyAll();
            }
        }

        // ---- localhost serving ----

        /** Accept never blocks on serving: each client
         *  gets its own thread and a new client
         *  supersedes the old (MediaPlayer reconnecting
         *  to the same session while its old socket is
         *  dead/held). Bumping the generation first,
         *  then closing + interrupting the old client,
         *  means the old thread can no longer take
         *  from the ring (take gen-checks under the
         *  ring lock) and its blocked write/read fails
         *  at once: two clients never both drain. */
        private void acceptLoop() {
            while (!closed) {
                Socket client;
                try {
                    client = server.accept();
                } catch (Throwable t) {
                    if (closed) return;
                    continue;
                }
                Socket old;
                Thread oldThread;
                int gen;
                synchronized (ring) {
                    clientServed = true;
                    gen = ++clientGen;
                    old = clientSocket;
                    clientSocket = client;
                    oldThread = serveThread;
                    serveThread = null;
                    ring.notifyAll();
                }
                closeQuiet(old);
                if (oldThread != null)
                    oldThread.interrupt();
                if (closed) {
                    closeQuiet(client);
                    return;
                }
                final int g = gen;
                Thread t = new Thread(
                        () -> serveClient(client, g),
                        "builtin-proxy-serve");
                t.setDaemon(true);
                synchronized (ring) {
                    if (g == clientGen) serveThread = t;
                }
                t.start();
            }
        }

        private void serveClient(Socket client,
                int gen) {
            try {
                serve(client, gen);
            } catch (Throwable ignored) {
            } finally {
                closeQuiet(client);
                synchronized (ring) {
                    if (gen == clientGen) {
                        clientSocket = null;
                        serveThread = null;
                    }
                    ring.notifyAll();
                }
            }
        }

        private void serve(Socket client, int gen)
                throws Exception {
            if (closed || gen != clientGen) return;
            client.setTcpNoDelay(true);
            // Header phase only: a client that connects
            // and sends nothing must not hold the
            // session; serving itself is write-only.
            client.setSoTimeout(10000);
            InputStream in = client.getInputStream();
            // Drain request headers (bounded).
            int matched = 0, read = 0;
            while (read++ < 8192) {
                int b = in.read();
                if (b < 0) return;
                if (b == '\r' || b == '\n') {
                    if (++matched >= 4) break;
                } else matched = 0;
            }
            if (closed || gen != clientGen) return;
            client.setSoTimeout(0);
            OutputStream out = client.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\n"
                    + "Content-Type: video/mp2t\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n")
                    .getBytes("UTF-8"));
            out.flush();
            // Reused session, replacement client, bank
            // already in the ring: serve immediately
            // (started=true takes at once while the
            // ring is non-empty; the resume gate still
            // applies if it later drains). Only a
            // fresh first client gets the prebuffer
            // gate.
            boolean started = StartLogic
                    .builtinProxyServeImmediately(gen,
                            ringBytes());
            long[] drainedSince = {0};
            long[] takenSeq = {0};
            long paceDeadline = 0;
            while (!closed && gen == clientGen) {
                byte[] chunk = take(started, drainedSince,
                        gen, takenSeq);
                if (chunk == null) return;
                started = true;
                if (gen != clientGen) {
                    requeue(chunk, takenSeq[0]);
                    return;
                }
                // Serve in ~40ms slices, pace per slice
                // (StartLogic pace/slice notes): whole
                // 64KB+ chunks written then slept fed
                // the decoder burst-gap-burst -- slow
                // video, sound ok, thin bank (Ahmed
                // v0.9.187). Pace on the PTS/PCR-measured
                // rate; unmeasured falls back to bounded
                // seed pace. Preview/fullscreen share
                // this session, so both get the same
                // even feed on the one connection.
                int written = 0;
                while (written < chunk.length) {
                    if (closed || gen != clientGen) {
                        // Superseded mid-chunk: requeue
                        // only if nothing was written;
                        // a partial requeue would replay
                        // bytes out of order (TS resync
                        // gap is the lesser harm).
                        if (written == 0)
                            requeue(chunk, takenSeq[0]);
                        return;
                    }
                    long measured = mediaBitrateBps;
                    long rate = measured > 0 ? measured
                            : seedBitrateBps;
                    // Whole chunk, no 40ms slices/flushes
                    // (v0.9.191): slice quantization was
                    // part of the slow-motion feed; socket
                    // flow control paces the write.
                    int slice = chunk.length - written;
                    try {
                        out.write(chunk, written, slice);
                        out.flush();
                    } catch (Throwable t) {
                        // Superseded (socket closed
                        // under us) or client died:
                        // hand the chunk back for the
                        // next client if still in order
                        // and unwritten, then stop;
                        // never keep draining for a
                        // dead client.
                        if (written == 0)
                            requeue(chunk, takenSeq[0]);
                        return;
                    }
                    written += slice;
                    long pace = StartLogic
                            .builtinProxyPaceMs(slice, rate,
                                    aheadMs(), cushionMs,
                                    measured > 0);
                    // Deadline, not fixed sleep: write
                    // time + overshoot come off the next
                    // sleep, feed never drifts below
                    // realtime (slow motion, v0.9.188).
                    long now = System.currentTimeMillis();
                    paceDeadline = StartLogic
                            .builtinProxyPaceDeadline(
                                    paceDeadline, now, pace);
                    long sleep = paceDeadline - now;
                    if (sleep > 0) {
                        try { Thread.sleep(sleep); }
                        catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            }
        }

        // ---- upstream (one connection) ----

        /** Manual redirect hops, one connection at a
         *  time (Instinct 302 evidence: panel answers a
         *  channel address 302 to a different host, same
         *  port; platform player follows itself).
         *  HttpURLConnection auto-follow stops at
         *  http->https, so a cross-protocol 302 read as
         *  an empty/dead stream. Follow 301/302/303/
         *  307/308 cross-host, http->https allowed,
         *  https->http refused, <=5 hops, UA/Referer/
         *  Range preserved, each hop disconnected
         *  before the next opens. Returns connected at
         *  the final response; caller reads status. */
        private HttpURLConnection open(String url)
                throws Exception {
            return open(url, null);
        }

        private HttpURLConnection open(String url,
                String range) throws Exception {
            String cur = url;
            for (int hop = 0; ; hop++) {
                HttpURLConnection c =
                        (HttpURLConnection) new URL(cur)
                                .openConnection();
                // v239: connect10/read15 outlived
                // start timeout, silent host burned
                // attempts (HEVC LATM bytes0 http0).
                c.setConnectTimeout(StartLogic
                        .upstreamConnectTimeoutMs());
                c.setReadTimeout(StartLogic
                        .upstreamReadTimeoutMs());
                c.setInstanceFollowRedirects(false);
                if (!ua.isEmpty())
                    c.setRequestProperty("User-Agent", ua);
                if (!referer.isEmpty())
                    c.setRequestProperty("Referer",
                            referer);
                if (range != null)
                    c.setRequestProperty("Range", range);
                upstreamConn = c;
                upstreamOpenAtMs =
                        System.currentTimeMillis();
                int code = c.getResponseCode();
                if (code != 301 && code != 302
                        && code != 303 && code != 307
                        && code != 308)
                    return c;
                String loc =
                        c.getHeaderField("Location");
                c.disconnect();
                if (upstreamConn == c)
                    upstreamConn = null;
                if (loc == null || hop >= 5 || closed)
                    throw new Exception("HTTP " + code);
                String next = new URL(new URL(cur), loc)
                        .toString();
                if (!UpdateLogic.redirectAllowed(
                        cur, next, false))
                    throw new Exception("HTTP " + code
                            + " redirect refused");
                cur = next;
            }
        }

        private void produce() {
            try {
                if (mode == StartLogic.REMUX_VOD
                        && upstream.toLowerCase(
                                java.util.Locale.US)
                                .contains(".m3u8"))
                    produceHls();
                else if (mode == StartLogic.REMUX_VOD) {
                    try {
                        produceVodRemux(upstream);
                    } catch (Exception e) {
                        // Extensionless DASH: no .mpd in
                        // the address, extractor cannot
                        // demux a manifest. Peek the head
                        // (sequential, one connection) and
                        // hand a real MPD to the DASH
                        // producer instead of dying.
                        if (closed || remuxDelivered
                                || !peekIsMpd(upstream))
                            throw e;
                        produceDash();
                    }
                }
                else if (mode == StartLogic.REMUX_DASH)
                    produceDash();
                else if (hls) produceHls();
                else produceTsLive();
            } catch (Throwable t) {
                // Only reached when in-proxy reconnects
                // are spent (or a non-transient HLS
                // shape error): ending serve here hands
                // over to the normal retry ladder.
                if (!closed && error.isEmpty())
                    error = "proxy upstream failed"
                            + " DECIDED signal="
                            + "proxy-producer running=true"
                            + " producerDone=true"
                            + " upstreamBytes="
                            + upstreamBytes
                            + " http="
                            + lastUpstreamHttpStatus
                            + " cause="
                            + t.getClass().getSimpleName()
                            + (t.getMessage() == null ? ""
                                    : ": " + t.getMessage());
            } finally {
                transform.flush();
                synchronized (ring) {
                    producerDone = true;
                    ring.notifyAll();
                }
            }
        }

        /** Backoff gate shared by TS/HLS reconnects.
         *  True = retry now. Never before the first
         *  upstream media byte of the session
         *  (upstreamBytes==0: 401/403/wrong form must
         *  reach the ladder fast, StartLogic gate) --
         *  this covers TS, HLS playlist and HLS
         *  segment alike; once any media delivered,
         *  all three may ride a hiccup. Bounded by
         *  the StartLogic schedule (5 reconnects) and
         *  a ~20s outage window for STARTING an
         *  attempt (an attempt already running can
         *  still overshoot by its connect/read
         *  timeout). close() wakes the wait via ring
         *  notify + interrupt, so no reconnect starts
         *  after close. */
        private boolean reconnectWait(
                int consecutiveFailures,
                long outageStartMs) {
            if (closed) return false;
            long delay = StartLogic
                    .builtinProxyReconnectDelayMs(
                            upstreamBytes,
                            consecutiveFailures);
            if (delay < 0) return false;
            long elapsed = System.currentTimeMillis()
                    - outageStartMs;
            if (elapsed >= 20000) return false;
            if (!sleepUnlessClosed(Math.min(delay,
                    20000 - elapsed)))
                return false;
            upstreamReconnects++;
            return !closed;
        }

        private boolean sleepUnlessClosed(long ms) {
            long end = System.currentTimeMillis() + ms;
            synchronized (ring) {
                while (!closed) {
                    long left = end
                            - System.currentTimeMillis();
                    if (left <= 0) return true;
                    try {
                        ring.wait(left);
                    } catch (InterruptedException e) {
                        if (closed) return false;
                    }
                }
                return false;
            }
        }

        /** Live TS: EOF is a drop, not an ending.
         *  Reconnect the same URL/UA/Referer keeping
         *  ring, client and transform state. The old
         *  connection is disconnected inside
         *  streamOnce before any backoff/reconnect,
         *  so never two upstream at once. A
         *  connection that delivered real media
         *  resets the failure budget (StartLogic
         *  builtinProxyReconnectBudgetReset: burst-
         *  then-close flapping that keeps delivering
         *  rides inside the proxy, player never
         *  EOFs); a server delivering nothing
         *  exhausts it and the ladder decides. */
        private void produceTsLive() throws Exception {
            int failures = 0;
            long outageStartMs = 0;
            while (!closed) {
                long connStartMs =
                        System.currentTimeMillis();
                try {
                    streamOnce(upstream);
                } catch (Throwable t) {
                    if (closed) return;
                }
                if (closed) return;
                long now = System.currentTimeMillis();
                if (StartLogic
                        .builtinProxyReconnectBudgetReset(
                                now - connStartMs,
                                streamBytes)) {
                    failures = 0;
                    outageStartMs = now;
                } else if (failures == 0) {
                    outageStartMs = now;
                }
                failures++;
                transform.onUpstreamReconnect();
                if (!reconnectWait(failures,
                        outageStartMs)) {
                    if (!closed)
                        throw new Exception(upstreamBytes
                                <= 0
                                ? "proxy upstream failed"
                                        + " before first byte"
                                : "proxy upstream failed"
                                        + " after reconnects");
                    return;
                }
            }
        }

        /** One upstream connection, fed to the
         *  transform. Returns at EOF, throws on
         *  error/read timeout; streamBytes holds this
         *  connection's bytes either way. Always
         *  disconnects before returning/throwing. */
        private long streamOnce(String url)
                throws Exception {
            streamBytes = 0;
            lastUpstreamHttpStatus = 0;
            HttpURLConnection c = open(url);
            upstreamConn = c;
            // Status first: getInputStream() throws on
            // 401/403 and would hide the code from
            // Info/ladder. Headers only; body streams.
            try {
                lastUpstreamHttpStatus =
                        c.getResponseCode();
            } catch (Throwable t) {
                if (upstreamConn == c)
                    upstreamConn = null;
                c.disconnect();
                if (t instanceof Exception)
                    throw (Exception) t;
                throw new Exception(t);
            }
            try (InputStream in = c.getInputStream()) {
                upstreamStream = in;
                feedTs(in);
            } finally {
                upstreamStream = null;
                if (upstreamConn == c)
                    upstreamConn = null;
                c.disconnect();
            }
            return streamBytes;
        }

        private void feedTs(InputStream in)
                throws Exception {
            byte[] buf = new byte[64 * 1024];
            int n;
            while (!closed
                    && (n = in.read(buf)) > 0) {
                upstreamBytes += n;
                streamBytes += n;
                transform.feed(buf, 0, n);
            }
        }

        private String fetchText(String url)
                throws Exception {
            lastUpstreamHttpStatus = 0;
            HttpURLConnection c = open(url);
            // Registered like a TS connection so
            // close() disconnects a hung playlist
            // fetch at once instead of leaving it
            // beside the next session's upstream.
            upstreamConn = c;
            try {
                lastUpstreamHttpStatus =
                        c.getResponseCode();
            } catch (Throwable t) {
                if (upstreamConn == c)
                    upstreamConn = null;
                c.disconnect();
                if (t instanceof Exception)
                    throw (Exception) t;
                throw new Exception(t);
            }
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(
                            c.getInputStream(), "UTF-8"))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null)
                    sb.append(line).append('\n');
                return sb.toString();
            } finally {
                if (upstreamConn == c)
                    upstreamConn = null;
                c.disconnect();
            }
        }

        /** Playlist fetch with the same bounded
         *  reconnect budget as TS. */
        private String fetchTextWithRetry(String url)
                throws Exception {
            int failures = 0;
            long outageStartMs = 0;
            while (!closed) {
                try {
                    return fetchText(url);
                } catch (Throwable t) {
                    if (closed) break;
                    long now =
                            System.currentTimeMillis();
                    if (failures == 0)
                        outageStartMs = now;
                    failures++;
                    if (!reconnectWait(failures,
                            outageStartMs)) {
                        if (t instanceof Exception)
                            throw (Exception) t;
                        throw new Exception(t);
                    }
                }
            }
            throw new Exception("proxy closed");
        }

        /** One HLS segment: EOF is completion. A
         *  0-byte failure retries the same segment on
         *  the bounded budget; a partial failure is
         *  NOT refetched (that would duplicate the
         *  prefix already in the ring) -- the caller
         *  moves to the next segment / refreshes the
         *  playlist and the seen-set keeps this one
         *  from being fetched again. */
        private void produceSegment(String seg)
                throws Exception {
            int failures = 0;
            long outageStartMs = 0;
            while (!closed) {
                try {
                    streamOnce(seg);
                    return;
                } catch (Throwable t) {
                    if (closed) return;
                    if (streamBytes > 0) {
                        transform.onUpstreamReconnect();
                        return;
                    }
                    long now =
                            System.currentTimeMillis();
                    if (failures == 0)
                        outageStartMs = now;
                    failures++;
                    if (!reconnectWait(failures,
                            outageStartMs)) {
                        if (t instanceof Exception)
                            throw (Exception) t;
                        throw new Exception(t);
                    }
                }
            }
        }

        private void produceHls() throws Exception {
            String playlistUrl = upstream;
            String text = fetchTextWithRetry(playlistUrl);
            // Master playlist: highest-bandwidth variant.
            if (text.contains("#EXT-X-STREAM-INF")) {
                String best = null;
                long bestBw = -1;
                String[] lines = text.split("\n");
                for (int i = 0; i < lines.length; i++) {
                    if (!lines[i].startsWith(
                            "#EXT-X-STREAM-INF")) continue;
                    long bw = 0;
                    int p = lines[i].indexOf("BANDWIDTH=");
                    if (p >= 0) {
                        int e = p + 10;
                        while (e < lines[i].length()
                                && Character.isDigit(
                                        lines[i].charAt(e)))
                            e++;
                        try {
                            bw = Long.parseLong(lines[i]
                                    .substring(p + 10, e));
                        } catch (Exception ignored) { }
                    }
                    for (int j = i + 1;
                            j < lines.length; j++) {
                        String u = lines[j].trim();
                        if (u.isEmpty()
                                || u.startsWith("#"))
                            continue;
                        if (bw > bestBw) {
                            bestBw = bw;
                            best = resolve(playlistUrl, u);
                        }
                        break;
                    }
                }
                if (best == null)
                    throw new Exception("no variant");
                playlistUrl = best;
                text = fetchTextWithRetry(playlistUrl);
            }
            // fMP4 HLS: init segment declared by
            // #EXT-X-MAP, media segments are moof/mdat.
            int mapAt = text.indexOf("#EXT-X-MAP:");
            if (mapAt >= 0) {
                int uriAt = text.indexOf("URI=\"", mapAt);
                if (uriAt >= 0) {
                    int uriEnd = text.indexOf('"',
                            uriAt + 5);
                    if (uriEnd > uriAt) {
                        produceHlsFmp4(playlistUrl, text,
                                text.substring(uriAt + 5,
                                        uriEnd));
                        return;
                    }
                }
            }
            HashSet<String> seen = new HashSet<>();
            boolean first = true;
            while (!closed) {
                List<String> segments =
                        new ArrayList<>();
                List<Long> segDurMs = new ArrayList<>();
                long nextDurMs = 0;
                int targetSec = 6;
                boolean ended = false;
                for (String raw : text.split("\n")) {
                    String line = raw.trim();
                    if (line.startsWith(
                            "#EXT-X-TARGETDURATION:")) {
                        try {
                            targetSec = Integer.parseInt(
                                    line.substring(22)
                                            .trim());
                        } catch (Exception ignored) { }
                    } else if (line.startsWith(
                            "#EXTINF:")) {
                        try {
                            String v = line.substring(8);
                            int comma = v.indexOf(',');
                            if (comma >= 0)
                                v = v.substring(0, comma);
                            nextDurMs = (long) (Double
                                    .parseDouble(v.trim())
                                    * 1000);
                        } catch (Exception ignored) { }
                    } else if (line.equals("#EXT-X-ENDLIST")) {
                        ended = true;
                    } else if (!line.isEmpty()
                            && !line.startsWith("#")) {
                        segments.add(resolve(
                                playlistUrl, line));
                        segDurMs.add(nextDurMs);
                        nextDurMs = 0;
                    }
                }
                boolean vodHls = mode
                        == StartLogic.REMUX_VOD;
                if (vodHls && ended && first) {
                    long total = 0;
                    for (long d : segDurMs) total += d;
                    if (total > 0) durationMs = total;
                }
                // Live fresh start banks the last
                // segments (cushion behind picture);
                // VOD remux starts at the resume/seek
                // offset segment, never near the end.
                int from = first && !vodHls
                        ? Math.max(0, segments.size() - 3)
                        : 0;
                if (vodHls && first && offsetMs > 0) {
                    long cum = 0;
                    while (from < segments.size()
                            && segDurMs.get(from) > 0
                            && cum + segDurMs.get(from)
                                    <= offsetMs) {
                        cum += segDurMs.get(from);
                        from++;
                    }
                    startPosMs = cum;
                }
                first = false;
                boolean any = false;
                for (int i = from;
                        i < segments.size() && !closed;
                        i++) {
                    String seg = segments.get(i);
                    if (!seen.add(seg)) continue;
                    any = true;
                    produceSegment(seg);
                }
                if (ended) {
                    endedCleanly = !closed;
                    return;
                }
                Thread.sleep(Math.max(1000,
                        targetSec * 500L));
                text = fetchTextWithRetry(playlistUrl);
                if (!any && seen.size() > 512)
                    seen.clear();
            }
        }

        private static String resolve(String base,
                String ref) throws Exception {
            return new URL(new URL(base), ref)
                    .toString();
        }

        // ---- remux producers (VOD + DASH) ----
        //
        // Both demux encoded samples and mux TS via
        // TsMux, then feed the SAME TsTransform the
        // live path uses: AC3/EAC3/DTS/MP2 audio is
        // decoded to AAC there (where the box ships a
        // decoder), video passes byte-identical, ring
        // bank + pacing + one upstream are unchanged.
        // PTS rebases so the first sample sits at 1.4s
        // (broadcast-style start; stagefright handles
        // a 0 PTS start badly on some boxes), and
        // startPosMs carries the absolute position.

        private void feedMuxed(TsMux mux) {
            if (mux.size() == 0) return;
            remuxDelivered = true;
            byte[] ts = mux.drain();
            upstreamBytes += ts.length;
            transform.feed(ts, 0, ts.length);
        }

        private byte[] fetchBytes(String url,
                long rangeStart, long rangeEnd)
                throws Exception {
            lastUpstreamHttpStatus = 0;
            HttpURLConnection c = open(url,
                    rangeStart >= 0 ? "bytes="
                            + rangeStart + "-"
                            + (rangeEnd >= rangeStart
                                    ? Long.toString(
                                            rangeEnd)
                                    : "") : null);
            upstreamConn = c;
            try {
                lastUpstreamHttpStatus =
                        c.getResponseCode();
                if (lastUpstreamHttpStatus >= 400)
                    throw new Exception("HTTP "
                            + lastUpstreamHttpStatus);
                try (InputStream in =
                        c.getInputStream()) {
                    upstreamStream = in;
                    ByteArrayOutputStream bos =
                            new ByteArrayOutputStream();
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while (!closed
                            && (n = in.read(buf)) > 0)
                        bos.write(buf, 0, n);
                    return bos.toByteArray();
                }
            } finally {
                upstreamStream = null;
                if (upstreamConn == c) upstreamConn = null;
                c.disconnect();
            }
        }

        /** Generic audio (Opus/Vorbis/FLAC/PCM): no TS
         *  stream_type plays, so decode to PCM with
         *  the platform decoder and re-encode AAC,
         *  muxed as AAC. Counters feed the same
         *  silent-transform watchdog as live. */
        private final class GenericAudio {
            private final PlatformPcmDecoder decoder;
            private final AacEncoder encoder =
                    new AacEncoder();
            private final List<PlatformPcmDecoder.Pcm>
                    pcmOut = new ArrayList<>();
            private final List<AacEncoder.Frame> aacOut =
                    new ArrayList<>();

            GenericAudio(String mime) {
                this(mime, null);
            }

            GenericAudio(String mime, byte[] csd) {
                decoder = new PlatformPcmDecoder(mime,
                        csd);
                transformActive = true;
            }

            void feed(TsMux mux, byte[] data, int off,
                    int len, long ptsUs) {
                if (transformFirstFrameAtMs == 0)
                    transformFirstFrameAtMs =
                            System.currentTimeMillis();
                transformFramesIn++;
                pcmOut.clear();
                decoder.decodePipelined(data, off, len,
                        Math.max(0, ptsUs), pcmOut);
                pump(mux);
            }

            void pump(TsMux mux) {
                for (PlatformPcmDecoder.Pcm pcm : pcmOut) {
                    if (transformPcmPeak == 0)
                        transformPcmPeak = peak(pcm.data);
                    aacOut.clear();
                    encoder.encode(pcm, aacOut);
                    writeAac(mux);
                }
                pcmOut.clear();
            }

            void flush(TsMux mux) {
                for (int i = 0; i < 40; i++) {
                    pcmOut.clear();
                    decoder.pump(pcmOut, 5000);
                    boolean any = !pcmOut.isEmpty();
                    pump(mux);
                    if (!any
                            && decoder.pendingCount() == 0)
                        break;
                }
                aacOut.clear();
                encoder.flush(aacOut);
                writeAac(mux);
            }

            private void writeAac(TsMux mux) {
                for (AacEncoder.Frame f : aacOut) {
                    byte[] adts = TsMux.adts(f.data, 0,
                            f.data.length, 2,
                            TsMux.adtsRateIndex(
                                    encoder.rate()),
                            Math.max(1,
                                    encoder.channels()));
                    mux.writeAudio(adts, 0, adts.length,
                            f.ptsUs);
                    transformAacFrames++;
                }
                aacOut.clear();
            }

            private int peak(byte[] d) {
                for (int i = 0; i + 1 < d.length; i += 2) {
                    int s = Math.abs((short) ((d[i]
                            & 0xff) | (d[i + 1] << 8)));
                    if (s > 0) return s;
                }
                return 0;
            }

            void release() {
                decoder.release();
                encoder.release();
            }
        }

        /** Shared remux state: mux + config prepend +
         *  audio shaping for one session. */
        private final class Remuxer {
            final TsMux mux = new TsMux();
            byte[] videoConfig; // Annex-B SPS/PPS etc
            int nalLenSize = 4;
            boolean videoAnnexB; // samples already Annex-B
            int[] asc; // AAC {profile, rateIdx, channels}
            GenericAudio generic;
            long rebaseUs = Long.MIN_VALUE;
            boolean tablesWritten;

            void configure(int videoType, int audioType) {
                mux.configure(videoType, audioType);
            }

            long rebase(long ptsUs) {
                if (rebaseUs == Long.MIN_VALUE) {
                    rebaseUs = ptsUs - 1400000L;
                    startPosMs = Math.max(0,
                            ptsUs / 1000);
                }
                return ptsUs - rebaseUs;
            }

            void video(byte[] data, int off, int len,
                    long ptsUs, long dtsUs,
                    boolean keyframe) {
                long pts = rebase(ptsUs);
                long dts = dtsUs >= 0
                        ? dtsUs - rebaseUs : -1;
                if (keyframe || !tablesWritten) {
                    mux.writeTables();
                    tablesWritten = true;
                }
                byte[] sample = data;
                int sOff = off, sLen = len;
                if (!videoAnnexB
                        && !TsMux.isAnnexB(data, off, len)) {
                    byte[] conv = TsMux.annexB(data, off,
                            len, nalLenSize);
                    if (conv != null) {
                        sample = conv;
                        sOff = 0;
                        sLen = conv.length;
                    }
                }
                if (keyframe && videoConfig != null) {
                    byte[] joined = new byte[
                            videoConfig.length + sLen];
                    System.arraycopy(videoConfig, 0,
                            joined, 0,
                            videoConfig.length);
                    System.arraycopy(sample, sOff, joined,
                            videoConfig.length, sLen);
                    sample = joined;
                    sOff = 0;
                    sLen = joined.length;
                }
                mux.writeVideo(sample, sOff, sLen, pts,
                        dts, keyframe);
                feedMuxed(mux);
            }

            void audio(byte[] data, int off, int len,
                    long ptsUs) {
                long pts = rebase(ptsUs);
                if (generic != null) {
                    generic.feed(mux, data, off, len, pts);
                    feedMuxed(mux);
                    return;
                }
                if (asc != null
                        && !TsMux.isAdts(data, off, len)) {
                    byte[] adts = TsMux.adts(data, off,
                            len, asc[0], asc[1], asc[2]);
                    mux.writeAudio(adts, 0, adts.length,
                            pts);
                } else {
                    mux.writeAudio(data, off, len, pts);
                }
                feedMuxed(mux);
            }

            void flush() {
                if (generic != null) {
                    generic.flush(mux);
                    feedMuxed(mux);
                }
            }

            void release() {
                if (generic != null) generic.release();
            }
        }

        /** VOD file (MKV/MP4/MOV/WebM/AVI...):
         *  MediaExtractor demuxes what MediaPlayer
         *  could not play/sound, samples mux to TS.
         *  Seek = new session at offsetMs (extractor
         *  seekTo keyframe); ring backpressure banks
         *  the cushion and pauses the extractor read,
         *  so one upstream connection, no whole-file
         *  download. */
        private void produceVodRemux(String url) throws Exception {
            android.media.MediaExtractor ex =
                    new android.media.MediaExtractor();
            extractor = ex;
            Remuxer remux = new Remuxer();
            try {
                Map<String, String> headers =
                        new HashMap<>();
                if (!ua.isEmpty())
                    headers.put("User-Agent", ua);
                if (!referer.isEmpty())
                    headers.put("Referer", referer);
                ex.setDataSource(url, headers);
                int videoTrack = -1, audioTrack = -1;
                String videoMime = "", audioMime = "";
                long durUs = 0;
                for (int i = 0;
                        i < ex.getTrackCount(); i++) {
                    android.media.MediaFormat f =
                            ex.getTrackFormat(i);
                    String mime = f.getString(
                            android.media.MediaFormat
                                    .KEY_MIME);
                    if (mime == null) continue;
                    if (f.containsKey(
                            android.media.MediaFormat
                                    .KEY_DURATION))
                        durUs = Math.max(durUs, f.getLong(
                                android.media.MediaFormat
                                        .KEY_DURATION));
                    if (mime.startsWith("video/")
                            && videoTrack < 0
                            && TsMux.videoTypeForMime(
                                    mime) > 0) {
                        videoTrack = i;
                        videoMime = mime;
                    } else if (mime.startsWith("audio/")
                            && audioTrack < 0) {
                        audioTrack = i;
                        audioMime = mime;
                    }
                }
                if (durUs > 0) durationMs = durUs / 1000;
                if (videoTrack < 0 && audioTrack < 0)
                    throw new Exception(
                            "remux: no playable track");
                int videoType = TsMux.videoTypeForMime(
                        videoMime);
                int audioType = TsMux.audioTypeForMime(
                        audioMime);
                if (audioTrack >= 0 && (audioType == 0
                        || (transformAudio
                            && audioType
                                != TsMux.TYPE_AAC))) {
                    // Transform AC3/EAC3/DTS/MP2 and
                    // Opus/Vorbis/FLAC/PCM: decode->AAC
                    // where the box ships a decoder.
                    // No decoder + known type: keep
                    // original (passthrough may sound);
                    // unknown type: picture-only honest.
                    if (StartLogic.remuxTransformAudio(
                            transformAudio, audioType,
                            PlatformPcmDecoder.available(
                                    audioMime))) {
                        audioType = TsMux.TYPE_AAC;
                        remux.generic = new GenericAudio(
                                audioMime, csdBytes(ex
                                        .getTrackFormat(
                                                audioTrack)));
                        audioCodec = audioMime
                                .replace("audio/", "")
                                .toUpperCase(
                                        java.util.Locale.US);
                    } else if (audioType == 0) {
                        transformMissingCodec = audioMime
                                .replace("audio/", "")
                                .toUpperCase(
                                        java.util.Locale.US);
                        transformMissingDropped = true;
                        audioTrack = -1;
                    } else {
                        transformMissingCodec =
                                codecLabelForMime(audioMime);
                        transformMissingDropped = false;
                    }
                }
                if (audioTrack >= 0 && audioCodec.isEmpty())
                    audioCodec = codecLabelForMime(
                            audioMime);
                // Codec config: csd-0/csd-1.
                if (videoTrack >= 0) {
                    android.media.MediaFormat f =
                            ex.getTrackFormat(videoTrack);
                    remux.videoConfig = csdAnnexB(f,
                            videoMime);
                    ex.selectTrack(videoTrack);
                }
                if (audioTrack >= 0) {
                    android.media.MediaFormat f =
                            ex.getTrackFormat(audioTrack);
                    if (audioType == TsMux.TYPE_AAC
                            && remux.generic == null)
                        remux.asc = ascFromFormat(f);
                    ex.selectTrack(audioTrack);
                }
                remux.configure(videoType, audioType);
                if (offsetMs > 0)
                    ex.seekTo(offsetMs * 1000,
                            android.media.MediaExtractor
                                    .SEEK_TO_PREVIOUS_SYNC);
                byte[] buf = new byte[1024 * 1024];
                boolean any = false;
                while (!closed) {
                    int track = ex.getSampleTrackIndex();
                    if (track < 0) break; // EOS
                    long size = ex.getSampleSize();
                    if (size <= 0) {
                        ex.advance();
                        continue;
                    }
                    if (size > buf.length)
                        buf = new byte[(int) size];
                    int n = ex.readSampleData(
                            java.nio.ByteBuffer.wrap(buf),
                            0);
                    if (n <= 0) {
                        ex.advance();
                        continue;
                    }
                    long ptsUs = ex.getSampleTime();
                    boolean key = (ex.getSampleFlags()
                            & android.media.MediaExtractor
                                    .SAMPLE_FLAG_SYNC) != 0;
                    if (track == videoTrack)
                        remux.video(buf, 0, n, ptsUs,
                                ptsUs, key);
                    else if (track == audioTrack)
                        remux.audio(buf, 0, n, ptsUs);
                    any = true;
                    ex.advance();
                }
                if (!any && !closed)
                    throw new Exception(
                            "remux: no samples");
                remux.flush();
                endedCleanly = !closed;
            } finally {
                remux.release();
                if (extractor == ex) extractor = null;
                try { ex.release(); }
                catch (Throwable ignored) { }
            }
        }

        private static String codecLabelForMime(
                String mime) {
            switch (mime) {
                case "audio/ac3": return "AC3";
                case "audio/eac3": return "EAC3";
                case "audio/vnd.dts":
                case "audio/vnd.dts.hd":
                case "audio/dts": return "DTS";
                case "audio/mp4a-latm": return "AAC";
                case "audio/mpeg":
                case "audio/mpeg-L2": return "MP2";
                default: return "";
            }
        }

        private static byte[] csdBytes(
                android.media.MediaFormat f) {
            try {
                if (f.containsKey("csd-0")) {
                    java.nio.ByteBuffer b =
                            f.getByteBuffer("csd-0");
                    if (b != null) {
                        byte[] csd = new byte[
                                b.remaining()];
                        b.get(csd);
                        return csd;
                    }
                }
            } catch (Throwable ignored) { }
            return null;
        }

        /** Extractor csd -> Annex-B config to prepend
         *  on keyframes. AVC: csd-0 SPS + csd-1 PPS
         *  (start codes usually present). HEVC: csd-0
         *  VPS/SPS/PPS concatenated. */
        private static byte[] csdAnnexB(
                android.media.MediaFormat f, String mime) {
            try {
                ByteArrayOutputStream o =
                        new ByteArrayOutputStream();
                for (String key : new String[]{"csd-0",
                        "csd-1"}) {
                    if (!f.containsKey(key)) continue;
                    java.nio.ByteBuffer b =
                            f.getByteBuffer(key);
                    if (b == null) continue;
                    byte[] csd = new byte[b.remaining()];
                    b.get(csd);
                    if (TsMux.isAnnexB(csd, 0,
                            csd.length)) {
                        o.write(csd, 0, csd.length);
                    } else if ("video/avc".equals(mime)) {
                        // Raw SPS/PPS without start code.
                        o.write(0); o.write(0); o.write(0);
                        o.write(1);
                        o.write(csd, 0, csd.length);
                    } else {
                        o.write(csd, 0, csd.length);
                    }
                }
                return o.size() > 0 ? o.toByteArray()
                        : null;
            } catch (Throwable t) {
                return null;
            }
        }

        private static int[] ascFromFormat(
                android.media.MediaFormat f) {
            try {
                if (f.containsKey("csd-0")) {
                    java.nio.ByteBuffer b =
                            f.getByteBuffer("csd-0");
                    if (b != null) {
                        byte[] csd = new byte[
                                b.remaining()];
                        b.get(csd);
                        int[] asc = TsMux.parseAsc(csd, 0,
                                csd.length);
                        if (asc != null) return asc;
                    }
                }
            } catch (Throwable ignored) { }
            int rate = 48000, channels = 2;
            try {
                if (f.containsKey(android.media
                        .MediaFormat.KEY_SAMPLE_RATE))
                    rate = f.getInteger(android.media
                            .MediaFormat.KEY_SAMPLE_RATE);
                if (f.containsKey(android.media
                        .MediaFormat.KEY_CHANNEL_COUNT))
                    channels = f.getInteger(android.media
                            .MediaFormat.KEY_CHANNEL_COUNT);
            } catch (Throwable ignored) { }
            return new int[]{2, TsMux.adtsRateIndex(rate),
                    Math.min(7, Math.max(1, channels))};
        }

        private boolean peekIsMpd(String url) {
            try {
                byte[] head = fetchBytes(url, 0, 8191);
                String text = new String(head, "UTF-8");
                return text.contains("<MPD");
            } catch (Throwable t) {
                return false;
            }
        }

        /** fMP4 HLS (#EXT-X-MAP): segments are moof/
         *  mdat, not TS; feeding them to the TS
         *  transform resyncs on garbage. Parse init
         *  once, mux samples like DASH. Live follows
         *  the window; VOD honours offsetMs. */
        private void produceHlsFmp4(String playlistUrl,
                String firstText, String mapUri)
                throws Exception {
            Remuxer remux = new Remuxer();
            try {
                byte[] initBytes = fetchBytes(resolve(
                        playlistUrl, mapUri), -1, -1);
                List<Fmp4.Track> tracks =
                        Fmp4.parseInit(initBytes);
                Fmp4.Track videoTrack = null;
                Fmp4.Track audioTrack = null;
                for (Fmp4.Track t : tracks) {
                    if (t.video && videoTrack == null)
                        videoTrack = t;
                    else if (!t.video
                            && audioTrack == null)
                        audioTrack = t;
                }
                if (videoTrack == null
                        && audioTrack == null)
                    throw new Exception(
                            "fMP4 HLS: init unusable");
                int videoType = videoTrack != null
                        ? TsMux.videoTypeForMime(
                                videoTrack.mime) : 0;
                int audioType = audioTrack != null
                        ? TsMux.audioTypeForMime(
                                audioTrack.mime) : 0;
                if (audioTrack != null && (audioType == 0
                        || (transformAudio && audioType
                                != TsMux.TYPE_AAC))) {
                    if (StartLogic.remuxTransformAudio(
                            transformAudio, audioType,
                            PlatformPcmDecoder.available(
                                    audioTrack.mime))) {
                        audioType = TsMux.TYPE_AAC;
                        remux.generic = new GenericAudio(
                                audioTrack.mime);
                        audioCodec = audioTrack.mime
                                .replace("audio/", "")
                                .toUpperCase(
                                        java.util.Locale.US);
                    } else if (audioType == 0) {
                        transformMissingCodec =
                                audioTrack.mime
                                        .replace("audio/", "")
                                        .toUpperCase(java.util
                                                .Locale.US);
                        transformMissingDropped = true;
                        audioTrack = null;
                    } else {
                        transformMissingCodec =
                                codecLabelForMime(
                                        audioTrack.mime);
                        transformMissingDropped = false;
                    }
                }
                if (audioTrack != null
                        && audioCodec.isEmpty())
                    audioCodec = codecLabelForMime(
                            audioTrack.mime);
                if (videoTrack != null) {
                    remux.nalLenSize =
                            videoTrack.nalLenSize;
                    remux.videoConfig = "video/avc"
                            .equals(videoTrack.mime)
                            ? Fmp4.avcConfigAnnexB(
                                    videoTrack
                                            .codecConfig)
                            : Fmp4.hevcConfigAnnexB(
                                    videoTrack
                                            .codecConfig);
                }
                if (audioTrack != null
                        && audioType == TsMux.TYPE_AAC
                        && remux.generic == null) {
                    remux.asc = audioTrack.codecConfig
                            != null ? TsMux.parseAsc(
                                    audioTrack
                                            .codecConfig,
                                    0, audioTrack
                                            .codecConfig
                                            .length)
                            : null;
                    if (remux.asc == null)
                        remux.asc = new int[]{2,
                                TsMux.adtsRateIndex(
                                        audioTrack
                                                .sampleRate
                                                > 0
                                                ? audioTrack
                                                        .sampleRate
                                                : 48000),
                                Math.min(7, Math.max(1,
                                        audioTrack
                                                .channels))};
                }
                remux.configure(videoType, audioType);
                String text = firstText;
                HashSet<String> seen = new HashSet<>();
                boolean first = true;
                boolean any = false;
                while (!closed) {
                    List<String> segments =
                            new ArrayList<>();
                    List<Long> segDurMs =
                            new ArrayList<>();
                    long nextDurMs = 0;
                    int targetSec = 6;
                    boolean ended = false;
                    for (String raw : text.split("\n")) {
                        String line = raw.trim();
                        if (line.startsWith(
                                "#EXT-X-TARGETDURATION:")) {
                            try {
                                targetSec = Integer
                                        .parseInt(line
                                                .substring(22)
                                                .trim());
                            } catch (Exception ignored) { }
                        } else if (line.startsWith(
                                "#EXTINF:")) {
                            try {
                                String v = line
                                        .substring(8);
                                int comma = v.indexOf(',');
                                if (comma >= 0)
                                    v = v.substring(0,
                                            comma);
                                nextDurMs = (long) (Double
                                        .parseDouble(
                                                v.trim())
                                        * 1000);
                            } catch (Exception ignored) { }
                        } else if (line.equals(
                                "#EXT-X-ENDLIST")) {
                            ended = true;
                        } else if (!line.isEmpty()
                                && !line.startsWith("#")) {
                            segments.add(resolve(
                                    playlistUrl, line));
                            segDurMs.add(nextDurMs);
                            nextDurMs = 0;
                        }
                    }
                    boolean vod = mode
                            == StartLogic.REMUX_VOD;
                    if (vod && ended && first) {
                        long total = 0;
                        for (long d : segDurMs)
                            total += d;
                        if (total > 0)
                            durationMs = total;
                    }
                    int from = first && !vod
                            ? Math.max(0,
                                    segments.size() - 3)
                            : 0;
                    if (vod && first && offsetMs > 0) {
                        long cum = 0;
                        while (from < segments.size()
                                && segDurMs.get(from) > 0
                                && cum + segDurMs
                                        .get(from)
                                        <= offsetMs) {
                            cum += segDurMs.get(from);
                            from++;
                        }
                        startPosMs = cum;
                    }
                    first = false;
                    for (int i = from;
                            i < segments.size()
                                    && !closed; i++) {
                        String seg = segments.get(i);
                        if (!seen.add(seg)) continue;
                        byte[] bytes = fetchBytes(seg,
                                -1, -1);
                        List<Fmp4.Sample> samples =
                                Fmp4.parseSegment(bytes,
                                        tracks);
                        muxDashSamples(remux, samples,
                                bytes, new ArrayList<>(),
                                null, videoTrack,
                                audioTrack);
                        if (!samples.isEmpty())
                            any = true;
                    }
                    if (ended) {
                        endedCleanly = !closed;
                        break;
                    }
                    sleepUnlessClosed(Math.max(1000,
                            targetSec * 500L));
                    text = fetchTextWithRetry(
                            playlistUrl);
                    if (seen.size() > 512) seen.clear();
                }
                if (!any && !closed)
                    throw new Exception(
                            "fMP4 HLS: no samples");
                remux.flush();
            } finally {
                remux.release();
            }
        }

        /** DASH: MPD -> init + media segments -> fMP4
         *  samples -> TS. Static (VOD) honours
         *  offsetMs; dynamic (live) follows the edge,
         *  refreshing the MPD and deduping segments. */
        private void produceDash() throws Exception {
            Remuxer remux = new Remuxer();
            try {
                produceDashInner(remux);
            } finally {
                remux.release();
            }
        }

        private void produceDashInner(Remuxer remux)
                throws Exception {
            String mpdText = fetchTextWithRetry(upstream);
            DashMpd.Manifest mf = DashMpd.parse(mpdText,
                    upstream);
            if (mf.encrypted && mf.video.isEmpty()
                    && mf.audio.isEmpty())
                throw new Exception(
                        "DRM DASH cannot play on Built-in");
            if (mf.durationMs > 0)
                durationMs = mf.durationMs;
            DashMpd.Representation videoRep =
                    pickVideo(mf);
            DashMpd.Representation audioRep =
                    pickAudio(mf);
            if (videoRep == null && audioRep == null)
                throw new Exception(
                        "DASH: no playable rendition");
            // SegmentBase single file: extractor demux
            // of the file itself is the proven path.
            DashMpd.Representation anyRep =
                    videoRep != null ? videoRep : audioRep;
            if (anyRep.mediaTemplate.isEmpty()
                    && anyRep.segmentUrls == null) {
                produceVodRemux(anyRep.baseUrl);
                return;
            }
            Fmp4.Track videoTrack = null;
            Fmp4.Track audioTrack = null;
            List<Fmp4.Track> allTracks =
                    new ArrayList<>();
            if (videoRep != null) {
                videoTrack = fetchInit(videoRep);
                if (videoTrack != null)
                    allTracks.add(videoTrack);
            }
            if (audioRep != null) {
                audioTrack = fetchInit(audioRep);
                if (audioTrack != null)
                    allTracks.add(audioTrack);
            }
            if (videoTrack == null && audioTrack == null)
                throw new Exception(
                        "DASH: init segment unusable");
            int videoType = videoTrack != null
                    ? TsMux.videoTypeForMime(
                            videoTrack.mime) : 0;
            int audioType = audioTrack != null
                    ? TsMux.audioTypeForMime(
                            audioTrack.mime) : 0;
            if (audioTrack != null && (audioType == 0
                    || (transformAudio && audioType
                            != TsMux.TYPE_AAC))) {
                if (StartLogic.remuxTransformAudio(
                        transformAudio, audioType,
                        PlatformPcmDecoder.available(
                                audioTrack.mime))) {
                    audioType = TsMux.TYPE_AAC;
                    remux.generic = new GenericAudio(
                            audioTrack.mime);
                    audioCodec = audioTrack.mime
                            .replace("audio/", "")
                            .toUpperCase(
                                    java.util.Locale.US);
                } else if (audioType == 0) {
                    transformMissingCodec = audioTrack.mime
                            .replace("audio/", "")
                            .toUpperCase(
                                    java.util.Locale.US);
                    transformMissingDropped = true;
                    audioTrack = null;
                    audioRep = null;
                } else {
                    transformMissingCodec =
                            codecLabelForMime(
                                    audioTrack.mime);
                    transformMissingDropped = false;
                }
            }
            if (audioTrack != null && audioCodec.isEmpty())
                audioCodec = codecLabelForMime(
                        audioTrack.mime);
            if (videoTrack != null) {
                remux.nalLenSize = videoTrack.nalLenSize;
                remux.videoConfig = "video/avc".equals(
                        videoTrack.mime)
                        ? Fmp4.avcConfigAnnexB(
                                videoTrack.codecConfig)
                        : Fmp4.hevcConfigAnnexB(
                                videoTrack.codecConfig);
            }
            if (audioTrack != null
                    && audioType == TsMux.TYPE_AAC
                    && remux.generic == null) {
                remux.asc = audioTrack.codecConfig != null
                        ? TsMux.parseAsc(
                                audioTrack.codecConfig, 0,
                                audioTrack.codecConfig
                                        .length)
                        : null;
                if (remux.asc == null)
                    remux.asc = new int[]{2,
                            TsMux.adtsRateIndex(
                                    audioTrack.sampleRate
                                            > 0
                                            ? audioTrack
                                                    .sampleRate
                                            : 48000),
                            Math.min(7, Math.max(1,
                                    audioTrack.channels))};
            }
            remux.configure(videoType, audioType);

            HashSet<String> seen = new HashSet<>();
            boolean any = false;
            while (!closed) {
                // Dynamic: start one cushion behind the
                // live edge (timeline enumeration from
                // the epoch would grow unbounded);
                // static: resume/seek offset.
                long segFromMs = offsetMs;
                if (mf.dynamic
                        && mf.availabilityStartMs > 0) {
                    long elapsed = System
                            .currentTimeMillis()
                            - mf.availabilityStartMs;
                    segFromMs = Math.max(0, elapsed
                            - Math.max(cushionMs, 30000));
                }
                List<DashMpd.Segment> vSegs =
                        videoRep != null
                                ? DashMpd.segments(
                                        videoRep, mf,
                                        segFromMs,
                                        System.currentTimeMillis())
                                : new ArrayList<>();
                List<DashMpd.Segment> aSegs =
                        audioRep != null
                                ? DashMpd.segments(
                                        audioRep, mf,
                                        segFromMs,
                                        System.currentTimeMillis())
                                : new ArrayList<>();
                // Merge by start time; fetch the pair
                // covering each window together so A/V
                // mux interleaved, not seconds apart.
                int vi = 0, ai = 0;
                boolean progressed = false;
                while (!closed && (vi < vSegs.size()
                        || ai < aSegs.size())) {
                    DashMpd.Segment vs = vi < vSegs.size()
                            ? vSegs.get(vi) : null;
                    DashMpd.Segment as = ai < aSegs.size()
                            ? aSegs.get(ai) : null;
                    boolean takeVideo = as == null
                            || (vs != null
                                    && vs.startMs
                                            <= as.startMs);
                    DashMpd.Segment seg = takeVideo
                            ? vs : as;
                    if (takeVideo) vi++; else ai++;
                    String seenKey = (takeVideo ? "v"
                            : "a") + seg.number + ":"
                            + seg.time + ":" + seg.url;
                    if (!seen.add(seenKey)) continue;
                    progressed = true;
                    List<Fmp4.Sample> samples =
                            fetchSegmentSamples(seg,
                                    allTracks, any);
                    // Pair segment of the other track
                    // starting in the same window.
                    List<Fmp4.Sample> paired =
                            new ArrayList<>();
                    byte[][] pairedBytes =
                            new byte[1][];
                    if (takeVideo && as != null
                            && Math.abs(as.startMs
                                    - seg.startMs)
                                    <= Math.max(1000,
                                            seg.durationMs)) {
                        ai++;
                        String k = "a" + as.number + ":"
                                + as.time + ":" + as.url;
                        if (seen.add(k))
                            paired = fetchSegmentSamples(
                                    as, allTracks, any,
                                    pairedBytes);
                    } else if (!takeVideo && vs != null
                            && Math.abs(vs.startMs
                                    - seg.startMs)
                                    <= Math.max(1000,
                                            seg.durationMs)) {
                        vi++;
                        String k = "v" + vs.number + ":"
                                + vs.time + ":" + vs.url;
                        if (seen.add(k))
                            paired = fetchSegmentSamples(
                                    vs, allTracks, any,
                                    pairedBytes);
                    }
                    muxDashSamples(remux, samples,
                            lastSegmentBytes, paired,
                            pairedBytes[0], videoTrack,
                            audioTrack);
                    if (!samples.isEmpty()
                            || !paired.isEmpty())
                        any = true;
                }
                if (!mf.dynamic) break;
                if (!any && !progressed)
                    throw new Exception(
                            "DASH live: no segments");
                // Follow the edge: wait, refresh MPD,
                // dedupe keeps us from refetching.
                sleepUnlessClosed(2000);
                if (closed) return;
                try {
                    String fresh =
                            fetchTextWithRetry(upstream);
                    DashMpd.Manifest mf2 = DashMpd.parse(
                            fresh, upstream);
                    if (!mf2.video.isEmpty()
                            || !mf2.audio.isEmpty()) {
                        mf = mf2;
                        DashMpd.Representation v2 =
                                pickVideo(mf);
                        DashMpd.Representation a2 =
                                pickAudio(mf);
                        if (v2 != null) videoRep = v2;
                        if (a2 != null) audioRep = a2;
                    }
                } catch (Throwable t) {
                    if (!any) throw t instanceof Exception
                            ? (Exception) t
                            : new Exception(t);
                    // Hiccup after media delivered:
                    // keep following with the old MPD.
                    sleepUnlessClosed(2000);
                }
                if (seen.size() > 4096) seen.clear();
            }
            if (!any && !closed)
                throw new Exception("DASH: no samples");
            remux.flush();
            endedCleanly = !closed && !mf.dynamic;
        }

        private byte[] lastSegmentBytes;

        private List<Fmp4.Sample> fetchSegmentSamples(
                DashMpd.Segment seg,
                List<Fmp4.Track> tracks,
                boolean anyDelivered) throws Exception {
            return fetchSegmentSamples(seg, tracks,
                    anyDelivered, null);
        }

        /** Segment fetch: first segment fails fast to
         *  the ladder (wrong form/UA/403); after media
         *  delivered, bounded retries ride a hiccup. */
        private List<Fmp4.Sample> fetchSegmentSamples(
                DashMpd.Segment seg,
                List<Fmp4.Track> tracks,
                boolean anyDelivered, byte[][] bytesOut)
                throws Exception {
            int tries = anyDelivered ? 3 : 1;
            Exception last = null;
            for (int i = 0; i < tries && !closed; i++) {
                try {
                    byte[] bytes = fetchBytes(seg.url,
                            -1, -1);
                    if (bytesOut != null)
                        bytesOut[0] = bytes;
                    else
                        lastSegmentBytes = bytes;
                    return Fmp4.parseSegment(bytes,
                            tracks);
                } catch (Exception e) {
                    last = e;
                    if (i + 1 < tries)
                        sleepUnlessClosed(1000);
                }
            }
            if (closed) return new ArrayList<>();
            throw last != null ? last
                    : new Exception("DASH segment failed");
        }

        private void muxDashSamples(Remuxer remux,
                List<Fmp4.Sample> a, byte[] aBytes,
                List<Fmp4.Sample> b, byte[] bBytes,
                Fmp4.Track videoTrack,
                Fmp4.Track audioTrack) {
            // Interleave by DTS so TS order is playback
            // order across the two segment streams.
            List<Object[]> merged = new ArrayList<>();
            for (Fmp4.Sample s : a)
                merged.add(new Object[]{s, aBytes});
            for (Fmp4.Sample s : b)
                merged.add(new Object[]{s, bBytes});
            merged.sort((x, y) -> Long.compare(
                    ((Fmp4.Sample) x[0]).dtsUs,
                    ((Fmp4.Sample) y[0]).dtsUs));
            for (Object[] e : merged) {
                if (closed) return;
                Fmp4.Sample s = (Fmp4.Sample) e[0];
                byte[] bytes = (byte[]) e[1];
                if (bytes == null) continue;
                if (videoTrack != null
                        && s.trackId
                                == videoTrack.trackId)
                    remux.video(bytes, s.offset, s.size,
                            s.ptsUs, s.dtsUs, s.keyframe);
                else if (audioTrack != null
                        && s.trackId
                                == audioTrack.trackId)
                    remux.audio(bytes, s.offset, s.size,
                            s.ptsUs);
            }
        }

        private DashMpd.Representation pickVideo(
                DashMpd.Manifest mf) {
            if (mf.video.isEmpty()) return null;
            int[] heights = new int[mf.video.size()];
            long[] bws = new long[mf.video.size()];
            for (int i = 0; i < mf.video.size(); i++) {
                heights[i] = mf.video.get(i).height;
                bws[i] = mf.video.get(i).bandwidth;
            }
            int pick = StartLogic.dashPickVideo(heights,
                    bws, maxHeight);
            return pick >= 0 ? mf.video.get(pick) : null;
        }

        private DashMpd.Representation pickAudio(
                DashMpd.Manifest mf) {
            if (mf.audio.isEmpty()) return null;
            long[] bws = new long[mf.audio.size()];
            for (int i = 0; i < mf.audio.size(); i++)
                bws[i] = mf.audio.get(i).bandwidth;
            int pick = StartLogic.dashPickAudio(bws);
            return pick >= 0 ? mf.audio.get(pick) : null;
        }

        private Fmp4.Track fetchInit(
                DashMpd.Representation rep)
                throws Exception {
            String init = DashMpd.initUrl(rep);
            byte[] bytes;
            if (!init.isEmpty()) {
                bytes = fetchBytes(init, rep.initRangeStart,
                        rep.initRangeEnd);
            } else if (rep.initRangeStart >= 0) {
                bytes = fetchBytes(rep.baseUrl,
                        rep.initRangeStart,
                        rep.initRangeEnd);
            } else {
                return null;
            }
            List<Fmp4.Track> tracks =
                    Fmp4.parseInit(bytes);
            for (Fmp4.Track t : tracks)
                if (t.video == rep.video) return t;
            return tracks.isEmpty() ? null : tracks.get(0);
        }
    }

    // ------------------------------------------------------------------
    // MPEG-TS transform: PAT/PMT parse, audio PES
    // decode (platform codec) -> AAC encode -> TS remux.
    // Video and other PIDs pass byte-identical.
    // ------------------------------------------------------------------
    private static final class TsTransform {
        private final Session session;
        private final ByteArrayOutputStream pending =
                new ByteArrayOutputStream();
        private final ByteArrayOutputStream out =
                new ByteArrayOutputStream();
        private int pmtPid = -1;
        private int videoPid = -1;
        private long fpsFirstPts90k = -1;
        private long fpsMinRel90k;
        private long fpsMaxRel90k;
        private int fpsFrames;
        private final Map<Integer, AudioTrack> audio =
                new HashMap<>();
        private boolean released;
        /** Media-rate measurement: bytes out vs PES PTS
         *  progression (see Session.bitrateBps). */
        private long outBytesTotal;
        private long rateAnchorPts90k = -1;
        private long rateAnchorBytes;
        // PCR twin anchor: PES headers can be split
        // across TS packets (adaptation stuffing),
        // so PTS measurement may never land on some
        // providers; PCR in the adaptation field is
        // present every ~40ms regardless. Separate
        // anchor: PCR trails PTS, mixing the two
        // re-anchors forever.
        private long rateAnchorPcr90k = -1;
        private long rateAnchorPcrBytes;

        TsTransform(Session s) { session = s; }

        private static final class AudioTrack {
            int pid;
            int streamType;
            String mime = "";
            boolean transform;
            int continuity;
            long pesPts90k = -1;
            final ByteArrayOutputStream pes =
                    new ByteArrayOutputStream();
            boolean pesOpen;
            /** PES payload bytes still owed by the
             *  declared PES packet_length, -1 = unbounded
             *  (length 0). Respecting it keeps PES
             *  stuffing (often 0xff, an MP2 sync at
             *  nearly every byte) out of the splitter:
             *  stuffing fragments were a decode-call
             *  storm on the producer thread. */
            int pesRemaining = -1;
            PlatformPcmDecoder decoder;
            MediaCodec encoder;
            int encRate;
            int encChannels;
            long nextAacPtsUs = -1;
            /** Owned AAC mux clock: anchored once to the
             *  first audio PES PTS, advanced exactly
             *  1024 samples per AAC frame muxed. Codec
             *  output PTS (decoder and encoder) is never
             *  trusted: vendor codecs return 0/constant
             *  PTS, which put AAC far from video PTS and
             *  NuPlayer discarded it as late (silence). */
            long muxAacPtsUs = -1;
            /** PCM waiting for an encoder input buffer.
             *  Queued, never waited on (see
             *  PlatformPcmDecoder pipeline note): the
             *  old dequeueInputBuffer(10ms) per frame
             *  blocked the producer beside the decoder
             *  waits. Bounded in encodeAac. */
            final ArrayDeque<PlatformPcmDecoder.Pcm>
                    pendingPcm = new ArrayDeque<>();
            long pendingPcmMs;
            /** AAC encoder creation failure retry gate:
             *  creating a codec per audio frame on a box
             *  where it fails would stall the producer
             *  exactly like the old waits. */
            long encRetryAfterMs;
        }

        synchronized void feed(byte[] data, int off,
                int len) {
            if (released) return;
            pending.write(data, off, len);
            byte[] all = pending.toByteArray();
            int pos = 0;
            // Resync to 0x47.
            while (pos < all.length && all[pos] != 0x47)
                pos++;
            while (pos + 188 <= all.length) {
                if (all[pos] != 0x47) {
                    pos++;
                    while (pos < all.length
                            && all[pos] != 0x47) pos++;
                    continue;
                }
                packet(all, pos);
                pos += 188;
            }
            pending.reset();
            if (pos < all.length)
                pending.write(all, pos, all.length - pos);
            flushOut();
        }

        synchronized void flush() {
            for (AudioTrack t : audio.values()) {
                finishPes(t);
                // End of stream: bounded drain of the
                // codec pipeline (producer is done, this
                // wait cannot starve upstream reading).
                for (int i = 0; i < 40; i++) {
                    boolean lag = (t.decoder != null
                            && t.decoder.pendingCount()
                                    > 0)
                            || !t.pendingPcm.isEmpty();
                    if (!lag) break;
                    pumpTransform(t, 5000);
                    pumpEncoder(t);
                }
            }
            flushOut();
        }

        /** Upstream reconnected (or a segment was cut
         *  short): keep PAT/PMT, audio tracks and the
         *  decoder/encoder, but drop the partial TS
         *  packet and any open PES -- the new
         *  connection starts at an arbitrary byte and
         *  feed() resyncs to 0x47; gluing the old
         *  partial onto it would emit one corrupt
         *  packet. AAC PTS re-anchors to the new
         *  stream's PES PTS instead of drifting from
         *  the old timeline. */
        synchronized void onUpstreamReconnect() {
            if (released) return;
            pending.reset();
            fpsFirstPts90k = -1;
            fpsFrames = 0;
            rateAnchorPts90k = -1;
            rateAnchorPcr90k = -1;
            for (AudioTrack t : audio.values()) {
                t.pes.reset();
                t.pesOpen = false;
                t.nextAacPtsUs = -1;
                t.muxAacPtsUs = -1;
                // Queued PCM belongs to the old timeline;
                // muxing it after the reconnect would
                // insert stale audio at the new edge.
                t.pendingPcm.clear();
                t.pendingPcmMs = 0;
            }
        }

        synchronized void release() {
            released = true;
            for (AudioTrack t : audio.values()) {
                if (t.decoder != null) t.decoder.release();
                if (t.encoder != null) {
                    try { t.encoder.stop(); }
                    catch (Throwable ignored) { }
                    try { t.encoder.release(); }
                    catch (Throwable ignored) { }
                }
            }
            audio.clear();
        }

        private void flushOut() {
            if (out.size() == 0) return;
            byte[] b = out.toByteArray();
            out.reset();
            outBytesTotal += b.length;
            session.append(b, 0, b.length);
        }

        /** PES PTS seen: after a >=1s PTS span, bytes
         *  out over that span is the true stream rate,
         *  independent of download burst, transform
         *  speed, hold or reconnect time. */
        private void notePts(long pts90k) {
            if (pts90k < 0) return;
            if (rateAnchorPts90k < 0) {
                rateAnchorPts90k = pts90k;
                rateAnchorBytes = outBytesTotal
                        + out.size();
                return;
            }
            long diff = (pts90k - rateAnchorPts90k)
                    & 0x1ffffffffL;
            if (diff > 0x100000000L) {
                // PTS jumped backwards (reconnect/new
                // timeline): re-anchor, keep last rate.
                rateAnchorPts90k = pts90k;
                rateAnchorBytes = outBytesTotal
                        + out.size();
                return;
            }
            if (diff < 90000) return; // <1s span
            long bytes = outBytesTotal + out.size()
                    - rateAnchorBytes;
            if (bytes > 0)
                session.setMediaBitrate(
                        bytes * 8L * 90000L / diff);
            rateAnchorPts90k = pts90k;
            rateAnchorBytes = outBytesTotal + out.size();
        }

        private void noteVideoPts(long pts90k) {
            if (pts90k < 0
                    || session.measuredVideoFps > 0) return;
            if (fpsFirstPts90k < 0) {
                fpsFirstPts90k = pts90k;
                fpsMinRel90k = fpsMaxRel90k = 0;
                fpsFrames = 1;
                return;
            }
            long rel = (pts90k - fpsFirstPts90k)
                    & 0x1ffffffffL;
            if (rel > 0x100000000L) rel -= 0x200000000L;
            // Timeline jump (new programme/reconnect
            // without notice): restart the sample.
            if (rel < -90000 || rel > 90000L * 30) {
                fpsFirstPts90k = pts90k;
                fpsMinRel90k = fpsMaxRel90k = 0;
                fpsFrames = 1;
                return;
            }
            fpsFrames++;
            if (rel < fpsMinRel90k) fpsMinRel90k = rel;
            if (rel > fpsMaxRel90k) fpsMaxRel90k = rel;
            float fps = StartLogic.fpsFromPtsSpan(
                    fpsFrames, fpsMaxRel90k - fpsMinRel90k);
            if (fps > 0) session.measuredVideoFps = fps;
        }

        private void notePcr(long pcr90k) {
            if (pcr90k < 0) return;
            if (rateAnchorPcr90k < 0) {
                rateAnchorPcr90k = pcr90k;
                rateAnchorPcrBytes = outBytesTotal
                        + out.size();
                return;
            }
            long diff = (pcr90k - rateAnchorPcr90k)
                    & 0x1ffffffffL;
            if (diff > 0x100000000L) {
                rateAnchorPcr90k = pcr90k;
                rateAnchorPcrBytes = outBytesTotal
                        + out.size();
                return;
            }
            if (diff < 90000) return;
            long bytes = outBytesTotal + out.size()
                    - rateAnchorPcrBytes;
            if (bytes > 0)
                session.setMediaBitrate(
                        bytes * 8L * 90000L / diff);
            rateAnchorPcr90k = pcr90k;
            rateAnchorPcrBytes = outBytesTotal
                    + out.size();
        }

        private void packet(byte[] p, int o) {
            int pid = ((p[o + 1] & 0x1f) << 8)
                    | (p[o + 2] & 0xff);
            boolean start = (p[o + 1] & 0x40) != 0;
            int afc = (p[o + 3] >> 4) & 0x3;
            int payloadOff = o + 4;
            if (afc == 0) return;
            if (afc == 2 || afc == 3) {
                int afl = p[o + 4] & 0xff;
                if (afl >= 7
                        && (p[o + 5] & 0x10) != 0)
                    notePcr(((long) (p[o + 6] & 0xff)
                            << 25)
                            | ((long) (p[o + 7] & 0xff)
                                    << 17)
                            | ((long) (p[o + 8] & 0xff)
                                    << 9)
                            | ((long) (p[o + 9] & 0xff)
                                    << 1)
                            | ((p[o + 10] & 0xff) >> 7));
                payloadOff += 1 + afl;
                if (payloadOff > o + 188) return;
            }
            if (start && afc != 2 && pid != 0
                    && pid != pmtPid
                    && payloadOff + 14 <= o + 188
                    && p[payloadOff] == 0
                    && p[payloadOff + 1] == 0
                    && p[payloadOff + 2] == 1
                    && ((p[payloadOff + 7] & 0xff)
                            & 0x80) != 0) {
                long pesPts = parsePts(p, payloadOff + 9);
                notePts(pesPts);
                if (pid == videoPid) noteVideoPts(pesPts);
            }
            if (pid == 0) {
                parsePat(p, payloadOff, o + 188);
                out.write(p, o, 188);
                return;
            }
            if (pid == pmtPid) {
                byte[] rewritten = parsePmt(p, o,
                        payloadOff);
                out.write(rewritten, 0, 188);
                return;
            }
            AudioTrack t = audio.get(pid);
            if (t == null || !t.transform) {
                out.write(p, o, 188);
                return;
            }
            // Transformed audio: collect PES payload.
            if (afc == 2) return; // adaptation only
            if (start) {
                // Banked video reaches the ring before
                // any transform work for this PES, so
                // serving never waits on the codec.
                flushOut();
                finishPes(t);
                t.pes.reset();
                t.pesOpen = true;
                t.pesPts90k = -1;
                t.pesRemaining = -1;
                // PES header: 00 00 01 id len flags...
                if (payloadOff + 14 <= o + 188
                        && p[payloadOff] == 0
                        && p[payloadOff + 1] == 0
                        && p[payloadOff + 2] == 1) {
                    int pesLen = ((p[payloadOff + 4]
                            & 0xff) << 8)
                            | (p[payloadOff + 5] & 0xff);
                    int flags = p[payloadOff + 7] & 0xff;
                    int hdrLen = p[payloadOff + 8] & 0xff;
                    if ((flags & 0x80) != 0
                            && payloadOff + 14
                                    <= o + 188)
                        t.pesPts90k = parsePts(p,
                                payloadOff + 9);
                    payloadOff += 9 + hdrLen;
                    // packet_length counts from after the
                    // length field: 3 flag bytes + header
                    // extension + payload. 0 = unbounded.
                    if (pesLen > 0)
                        t.pesRemaining = Math.max(0,
                                pesLen - 3 - hdrLen);
                }
            }
            if (t.pesOpen && payloadOff < o + 188) {
                int take = o + 188 - payloadOff;
                if (t.pesRemaining >= 0) {
                    take = Math.min(take,
                            t.pesRemaining);
                    t.pesRemaining -= take;
                }
                if (take > 0)
                    t.pes.write(p, payloadOff, take);
            }
        }

        private static long parsePts(byte[] p, int o) {
            return (((long) (p[o] >> 1) & 0x7) << 30)
                    | ((long) (p[o + 1] & 0xff) << 22)
                    | (((long) (p[o + 2] >> 1) & 0x7f) << 15)
                    | ((long) (p[o + 3] & 0xff) << 7)
                    | ((p[o + 4] >> 1) & 0x7f);
        }

        private void parsePat(byte[] p, int o, int end) {
            int pointer = p[o] & 0xff;
            o += 1 + pointer;
            if (o + 12 > end) return;
            int sectionLen = ((p[o + 1] & 0x0f) << 8)
                    | (p[o + 2] & 0xff);
            int secEnd = Math.min(end, o + 3 + sectionLen
                    - 4);
            for (int i = o + 8; i + 4 <= secEnd; i += 4) {
                int program = ((p[i] & 0xff) << 8)
                        | (p[i + 1] & 0xff);
                int pid = ((p[i + 2] & 0x1f) << 8)
                        | (p[i + 3] & 0xff);
                if (program != 0) pmtPid = pid;
            }
        }

        /** Parse PMT, register audio tracks, rewrite
         *  transformed audio stream_type to AAC ADTS
         *  (0x0f) with its descriptors stripped. */
        private byte[] parsePmt(byte[] p, int o,
                int payloadOff) {
            byte[] copy = new byte[188];
            System.arraycopy(p, o, copy, 0, 188);
            int pointer = p[payloadOff] & 0xff;
            int s = payloadOff + 1 + pointer;
            if (s + 12 > o + 188) return copy;
            int sectionLen = ((p[s + 1] & 0x0f) << 8)
                    | (p[s + 2] & 0xff);
            int secEnd = s + 3 + sectionLen - 4;
            if (secEnd > o + 188) return copy;
            int progInfoLen = ((p[s + 10] & 0x0f) << 8)
                    | (p[s + 11] & 0xff);
            int i = s + 12 + progInfoLen;
            // Rebuild section without transformed-audio
            // descriptors; simpler: patch in place and
            // fix CRC only when no descriptor strip is
            // needed, else rebuild.
            ByteArrayOutputStream sec =
                    new ByteArrayOutputStream();
            sec.write(p, s, 12 + progInfoLen);
            boolean changed = false;
            int pcrPid = ((p[s + 8] & 0x1f) << 8)
                    | (p[s + 9] & 0xff);
            boolean pcrOnTransformed = false;
            while (i + 5 <= secEnd) {
                int type = p[i] & 0xff;
                int pid = ((p[i + 1] & 0x1f) << 8)
                        | (p[i + 2] & 0xff);
                int esInfoLen = ((p[i + 3] & 0x0f) << 8)
                        | (p[i + 4] & 0xff);
                if (StartLogic.builtinProxyAudioType(type))
                    registerAudio(pid, type);
                if (videoPid < 0 && (type == 0x1b
                        || type == 0x24 || type == 0x10
                        || type == 0x02 || type == 0x42))
                    videoPid = pid;
                AudioTrack t = audio.get(pid);
                if (t != null && t.transform) {
                    if (pid == pcrPid)
                        pcrOnTransformed = true;
                    sec.write(0x0f);
                    sec.write(p, i + 1, 2);
                    sec.write(0xf0);
                    sec.write(0);
                    changed = true;
                } else {
                    sec.write(p, i, 5 + esInfoLen);
                }
                i += 5 + esInfoLen;
            }
            if (!changed) return copy;
            byte[] section = sec.toByteArray();
            // PCR on the transformed audio PID would
            // vanish (muxed AAC carries no PCR): point
            // PCR at the video PID, whose packets pass
            // through with PCR intact.
            if (pcrOnTransformed && videoPid >= 0) {
                section[8] = (byte) ((section[8] & 0xe0)
                        | ((videoPid >> 8) & 0x1f));
                section[9] = (byte) (videoPid & 0xff);
            }
            int newLen = section.length - 3 + 4;
            section[1] = (byte) ((section[1] & 0xf0)
                    | ((newLen >> 8) & 0x0f));
            section[2] = (byte) (newLen & 0xff);
            long crc = crc32Mpeg(section, 0,
                    section.length);
            // Assemble packet: header + pointer 0 +
            // section + CRC + 0xff stuffing.
            byte[] pkt = new byte[188];
            java.util.Arrays.fill(pkt, (byte) 0xff);
            System.arraycopy(p, o, pkt, 0, 4);
            pkt[3] = (byte) ((pkt[3] & 0x0f) | 0x10);
            pkt[4] = 0;
            int n = Math.min(section.length, 188 - 5 - 4);
            System.arraycopy(section, 0, pkt, 5, n);
            int c = 5 + n;
            pkt[c] = (byte) (crc >> 24);
            pkt[c + 1] = (byte) (crc >> 16);
            pkt[c + 2] = (byte) (crc >> 8);
            pkt[c + 3] = (byte) crc;
            return pkt;
        }

        private void registerAudio(int pid, int type) {
            AudioTrack t = audio.get(pid);
            if (t != null && t.streamType == type) return;
            if (t == null) {
                t = new AudioTrack();
                t.pid = pid;
                audio.put(pid, t);
            }
            t.streamType = type;
            t.mime = StartLogic.builtinProxyAudioMime(type);
            long transforming = 0;
            for (AudioTrack x : audio.values())
                if (x.transform) transforming++;
            boolean decoderHere = !t.mime.isEmpty()
                    && PlatformPcmDecoder.available(t.mime);
            if (session.transformAudio
                    && !t.mime.isEmpty() && !decoderHere
                    && session.transformMissingCodec
                            .isEmpty()) {
                session.transformMissingCodec =
                        codecLabel(type);
                session.transformMissingDropped = false;
            }
            t.transform = session.transformAudio
                    && !t.mime.isEmpty()
                    && transforming < 2
                    && decoderHere;
            if (session.audioCodec.isEmpty())
                session.audioCodec = codecLabel(type);
            if (t.transform) {
                session.transformActive = true;
                session.audioCodec = codecLabel(type);
            }
        }

        private static String codecLabel(int type) {
            switch (type) {
                case 0x81: return "AC3";
                case 0x87: return "EAC3";
                case 0x8a: return "DTS";
                case 0x03:
                case 0x04: return "MP2";
                case 0x0f:
                case 0x11: return "AAC";
                default: return "";
            }
        }

        private void finishPes(AudioTrack t) {
            if (!t.pesOpen || t.pes.size() == 0) {
                t.pesOpen = false;
                // Still pump: PCM/AAC finished since the
                // last PES must not wait for the next one.
                pumpTransform(t, 0);
                return;
            }
            t.pesOpen = false;
            byte[] payload = t.pes.toByteArray();
            t.pes.reset();
            long ptsUs = t.pesPts90k >= 0
                    ? t.pesPts90k * 100L / 9 : -1;
            if (t.muxAacPtsUs < 0 && ptsUs >= 0)
                t.muxAacPtsUs = ptsUs;
            // Split into frames by validated codec
            // headers (StartLogic frame length): a raw
            // sync scan also matches sync bytes inside
            // compressed data, and every spurious frame
            // was another blocking decode call.
            List<int[]> frames = splitFrames(t, payload);
            List<PlatformPcmDecoder.Pcm> pcmOut =
                    new ArrayList<>();
            for (int[] f : frames) {
                if (session.transformFirstFrameAtMs == 0)
                    session.transformFirstFrameAtMs =
                            System.currentTimeMillis();
                session.transformFramesIn++;
                decodePipelined(t, payload, f[0], f[1],
                        Math.max(0, ptsUs), pcmOut);
                for (PlatformPcmDecoder.Pcm pcm : pcmOut)
                    encodeAac(t, pcm);
                pcmOut.clear();
                if (ptsUs >= 0)
                    ptsUs += StartLogic
                            .builtinProxyAudioFrameUs(
                                    t.streamType);
            }
            pumpTransform(t, 0);
            // Burst guard only: if audio lag is already
            // high (HLS segment downloaded fast, codec
            // pipeline full), wait in small slices for
            // the codec to catch up so AAC does not get
            // muxed seconds behind its video in TS
            // order. At realtime lag stays low and this
            // never runs: producer is not wait-bound.
            flushOut();
            int guard = 0;
            while (StartLogic.builtinProxyTransformLagHigh(
                            t.decoder == null ? 0
                                    : t.decoder
                                            .pendingCount(),
                            t.pendingPcmMs)
                    && guard++ < 20 && !session.closed) {
                int before = (t.decoder == null ? 0
                        : t.decoder.pendingCount());
                long beforeMs = t.pendingPcmMs;
                pumpTransform(t, 5000);
                int after = (t.decoder == null ? 0
                        : t.decoder.pendingCount());
                if (after >= before
                        && t.pendingPcmMs >= beforeMs)
                    break; // no progress: do not stall
            }
        }

        /** Collect finished PCM -> encoder, finished
         *  AAC -> TS out. timeoutUs bounds only the
         *  decoder output wait (lag guard / flush). */
        private void pumpTransform(AudioTrack t,
                long timeoutUs) {
            if (t.decoder != null) {
                List<PlatformPcmDecoder.Pcm> pcmOut =
                        new ArrayList<>();
                t.decoder.pump(pcmOut, timeoutUs);
                for (PlatformPcmDecoder.Pcm pcm : pcmOut)
                    encodeAac(t, pcm);
            }
            if (t.encoder != null)
                drainEncoder(t, timeoutUs);
        }

        private List<int[]> splitFrames(AudioTrack t,
                byte[] d) {
            // Validated syncs only, jumping by the
            // header frame length so sync bytes inside
            // compressed data are never visited. Slices
            // run sync-to-sync (a length off by a byte
            // or two at 44.1kHz AC3 still lands on the
            // next real sync by rescan).
            List<Integer> syncs = new ArrayList<>();
            int i = 0;
            while (i + 4 <= d.length) {
                int len = StartLogic
                        .builtinProxyAudioFrameLength(
                                t.streamType, d, i,
                                d.length - i);
                if (len > 0) {
                    syncs.add(i);
                    i += len;
                } else {
                    i++;
                }
            }
            List<int[]> frames = new ArrayList<>();
            for (int k = 0; k < syncs.size(); k++) {
                int from = syncs.get(k);
                int to = k + 1 < syncs.size()
                        ? syncs.get(k + 1) : d.length;
                if (to > from)
                    frames.add(new int[]{from, to - from});
            }
            if (frames.isEmpty() && d.length > 0)
                frames.add(new int[]{0, d.length});
            return frames;
        }

        private void decodePipelined(AudioTrack t,
                byte[] d, int off, int len, long ptsUs,
                List<PlatformPcmDecoder.Pcm> out) {
            try {
                if (t.decoder == null)
                    t.decoder = new PlatformPcmDecoder(
                            t.mime);
                t.decoder.decodePipelined(d, off, len,
                        ptsUs, out);
            } catch (Throwable e) {
                // Decoder failure: drop this frame; the
                // next PES retries. Picture untouched.
            }
        }

        /** Queue PCM for the AAC encoder and pump what
         *  the encoder accepts right now; never wait
         *  for an input buffer. Pending PCM is bounded
         *  (~2s): past that the oldest drops and AAC
         *  PTS re-anchors to the surviving PCM, so a
         *  wedged/slow encoder costs an audio gap, not
         *  the whole buffer bank. */
        private void encodeAac(AudioTrack t,
                PlatformPcmDecoder.Pcm pcm) {
            if (session.transformPcmPeak == 0) {
                byte[] d = pcm.data;
                int peak = 0;
                for (int i = 0; i + 1 < d.length; i += 2) {
                    int s = Math.abs((short) ((d[i] & 0xff)
                            | (d[i + 1] << 8)));
                    if (s > peak) peak = s;
                    if (peak > 0) break;
                }
                if (peak > 0) session.transformPcmPeak = peak;
            }
            t.pendingPcm.addLast(pcm);
            t.pendingPcmMs += pcmMs(pcm);
            while (t.pendingPcmMs > 2000
                    && t.pendingPcm.size() > 1) {
                PlatformPcmDecoder.Pcm dropped =
                        t.pendingPcm.pollFirst();
                t.pendingPcmMs -= pcmMs(dropped);
                t.nextAacPtsUs = -1; // re-anchor input
                // Mux clock jumps over the dropped audio
                // instead of re-anchoring backwards to
                // stale PTS (player drops late audio).
                if (t.muxAacPtsUs >= 0)
                    t.muxAacPtsUs += pcmMs(dropped) * 1000L;
            }
            pumpEncoder(t);
        }

        private static long pcmMs(
                PlatformPcmDecoder.Pcm pcm) {
            if (pcm.sampleRate <= 0 || pcm.channels <= 0)
                return 0;
            int samples = pcm.data.length
                    / pcm.channels / 2;
            return samples * 1000L / pcm.sampleRate;
        }

        private void pumpEncoder(AudioTrack t) {
            while (!t.pendingPcm.isEmpty()) {
                PlatformPcmDecoder.Pcm pcm =
                        t.pendingPcm.peekFirst();
                if (!ensureEncoder(t, pcm)) {
                    // Encoder cannot start: drop queued
                    // PCM, next PES retries creation.
                    t.pendingPcm.clear();
                    t.pendingPcmMs = 0;
                    return;
                }
                int inIdx;
                try {
                    inIdx = t.encoder
                            .dequeueInputBuffer(0);
                } catch (Throwable e) {
                    dropEncoder(t);
                    return;
                }
                if (inIdx < 0) break; // busy: stay queued
                t.pendingPcm.pollFirst();
                t.pendingPcmMs -= pcmMs(pcm);
                try {
                    byte[] stereo = toStereo(pcm);
                    int channels = Math.min(2,
                            pcm.channels);
                    java.nio.ByteBuffer in = t.encoder
                            .getInputBuffer(inIdx);
                    in.clear();
                    int n = Math.min(stereo.length,
                            in.remaining());
                    in.put(stereo, 0, n);
                    // Re-anchor after a drop/reconnect or
                    // a real PTS jump; small drift keeps
                    // the continuous AAC clock.
                    if (t.nextAacPtsUs < 0
                            || Math.abs(pcm.ptsUs
                                    - t.nextAacPtsUs)
                                    > 500000)
                        t.nextAacPtsUs = pcm.ptsUs;
                    long pts = t.nextAacPtsUs;
                    t.encoder.queueInputBuffer(inIdx, 0,
                            n, Math.max(0, pts), 0);
                    int samples = n / channels / 2;
                    t.nextAacPtsUs = Math.max(0, pts)
                            + samples * 1000000L
                                    / pcm.sampleRate;
                } catch (Throwable e) {
                    dropEncoder(t);
                    return;
                }
                drainEncoder(t, 0);
            }
            if (t.encoder != null) drainEncoder(t, 0);
        }

        private static MediaCodec createSoftwareEncoder() {
            try {
                MediaCodecList list = new MediaCodecList(
                        MediaCodecList.REGULAR_CODECS);
                for (MediaCodecInfo info
                        : list.getCodecInfos()) {
                    if (!info.isEncoder()) continue;
                    String name = info.getName()
                            .toLowerCase(
                                    java.util.Locale.US);
                    if (!name.startsWith("c2.android")
                            && !name.startsWith("omx.google"))
                        continue;
                    for (String ty
                            : info.getSupportedTypes())
                        if (MediaFormat.MIMETYPE_AUDIO_AAC
                                .equalsIgnoreCase(ty))
                            return MediaCodec
                                    .createByCodecName(
                                            info.getName());
                }
            } catch (Throwable ignored) { }
            return null;
        }

        private boolean ensureEncoder(AudioTrack t,
                PlatformPcmDecoder.Pcm pcm) {
            int channels = Math.min(2, pcm.channels);
            if (t.encoder != null
                    && t.encRate == pcm.sampleRate
                    && t.encChannels == channels)
                return true;
            if (System.currentTimeMillis()
                    < t.encRetryAfterMs)
                return false;
            try {
                if (t.encoder != null) {
                    try { t.encoder.stop(); }
                    catch (Throwable ignored) { }
                    t.encoder.release();
                    t.encoder = null;
                }
                MediaFormat fmt = MediaFormat
                        .createAudioFormat(
                                MediaFormat
                                        .MIMETYPE_AUDIO_AAC,
                                pcm.sampleRate,
                                channels);
                fmt.setInteger(MediaFormat.KEY_BIT_RATE,
                        channels > 1 ? 160000 : 96000);
                fmt.setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel
                                .AACObjectLC);
                fmt.setInteger(
                        MediaFormat.KEY_MAX_INPUT_SIZE,
                        65536);
                // Prefer software AAC encoder: vendor
                // HW AAC encoders on TV boxes can be
                // silent or prepend ADTS.
                t.encoder = createSoftwareEncoder();
                if (t.encoder == null)
                    t.encoder = MediaCodec
                            .createEncoderByType(
                                    MediaFormat
                                            .MIMETYPE_AUDIO_AAC);
                t.encoder.configure(fmt, null, null,
                        MediaCodec.CONFIGURE_FLAG_ENCODE);
                t.encoder.start();
                t.encRate = pcm.sampleRate;
                t.encChannels = channels;
                if (t.nextAacPtsUs < 0)
                    t.nextAacPtsUs = pcm.ptsUs;
                return true;
            } catch (Throwable e) {
                dropEncoder(t);
                t.encRetryAfterMs =
                        System.currentTimeMillis() + 5000;
                return false;
            }
        }

        private void dropEncoder(AudioTrack t) {
            if (t.encoder != null) {
                try { t.encoder.stop(); }
                catch (Throwable ignored) { }
                try { t.encoder.release(); }
                catch (Throwable ignored) { }
                t.encoder = null;
            }
            t.encRate = 0;
            t.encChannels = 0;
        }

        private void drainEncoder(AudioTrack t,
                long timeoutUs) {
            MediaCodec.BufferInfo info =
                    new MediaCodec.BufferInfo();
            for (;;) {
                int idx;
                try {
                    idx = t.encoder
                            .dequeueOutputBuffer(info,
                                    timeoutUs);
                } catch (Throwable e) {
                    dropEncoder(t);
                    return;
                }
                timeoutUs = 0;
                if (idx < 0) return;
                java.nio.ByteBuffer outBuf = t.encoder
                        .getOutputBuffer(idx);
                if (outBuf != null && info.size > 0
                        && (info.flags & MediaCodec
                                .BUFFER_FLAG_CODEC_CONFIG)
                                == 0) {
                    byte[] aac = new byte[info.size];
                    outBuf.position(info.offset);
                    outBuf.get(aac);
                    // Some vendor encoders prepend ADTS;
                    // muxAac adds its own, so strip an
                    // existing ADTS header (sync + frame
                    // length covering the buffer) or the
                    // double-wrapped frame is undecodable.
                    if (aac.length > 7
                            && (aac[0] & 0xff) == 0xff
                            && (aac[1] & 0xf6) == 0xf0) {
                        int adtsLen = ((aac[3] & 0x03) << 11)
                                | ((aac[4] & 0xff) << 3)
                                | ((aac[5] >> 5) & 0x07);
                        if (adtsLen == aac.length) {
                            byte[] raw = new byte[
                                    aac.length - 7];
                            System.arraycopy(aac, 7, raw,
                                    0, raw.length);
                            aac = raw;
                        }
                    }
                    session.transformAacFrames++;
                    // Owned clock, never encoder PTS.
                    long muxPts = t.muxAacPtsUs >= 0
                            ? t.muxAacPtsUs
                            : Math.max(0,
                                    info.presentationTimeUs);
                    muxAac(t, aac, muxPts);
                    if (t.encRate > 0)
                        t.muxAacPtsUs = muxPts
                                + 1024L * 1000000L
                                        / t.encRate;
                }
                t.encoder.releaseOutputBuffer(idx, false);
            }
        }

        private static byte[] toStereo(
                PlatformPcmDecoder.Pcm pcm) {
            if (pcm.channels <= 2) return pcm.data;
            int frames = pcm.data.length
                    / pcm.channels / 2;
            byte[] out = new byte[frames * 4];
            for (int i = 0; i < frames; i++) {
                int base = i * pcm.channels * 2;
                int l = sample(pcm.data, base)
                        + sample(pcm.data, base + 4) / 2;
                int r = sample(pcm.data, base + 2)
                        + sample(pcm.data, base + 4) / 2;
                putSample(out, i * 4, clamp(l));
                putSample(out, i * 4 + 2, clamp(r));
            }
            return out;
        }

        private static int sample(byte[] d, int o) {
            return (short) ((d[o] & 0xff)
                    | (d[o + 1] << 8));
        }

        private static int clamp(int v) {
            return Math.max(-32768,
                    Math.min(32767, v));
        }

        private static void putSample(byte[] d, int o,
                int v) {
            d[o] = (byte) v;
            d[o + 1] = (byte) (v >> 8);
        }

        /** AAC frame -> ADTS -> PES -> TS packets on
         *  the original audio PID. */
        private void muxAac(AudioTrack t, byte[] aac,
                long ptsUs) {
            int channels = Math.max(1, t.encChannels);
            int rateIdx = adtsRateIndex(t.encRate);
            int frameLen = aac.length + 7;
            ByteArrayOutputStream pes =
                    new ByteArrayOutputStream();
            // PES header with PTS.
            long pts90k = ptsUs * 9 / 100;
            pes.write(0); pes.write(0); pes.write(1);
            pes.write(0xc0);
            int pesLen = 3 + 5 + frameLen;
            pes.write((pesLen >> 8) & 0xff);
            pes.write(pesLen & 0xff);
            pes.write(0x80);
            pes.write(0x80); // PTS only
            pes.write(5);
            pes.write((int) (0x20
                    | (((pts90k >> 30) & 0x7) << 1) | 1));
            pes.write((int) (pts90k >> 22) & 0xff);
            pes.write((int) ((((pts90k >> 15) & 0x7f)
                    << 1) | 1));
            pes.write((int) (pts90k >> 7) & 0xff);
            pes.write((int) (((pts90k & 0x7f) << 1) | 1));
            // ADTS header.
            pes.write(0xff);
            pes.write(0xf1);
            // ADTS profile = AudioObjectType - 1; AAC LC
            // is object type 2, so profile 1. Writing 0
            // declared AAC Main: vendor decoders that
            // support LC/HE only then fail/silence the
            // track (Ahmed SW + Transform, no sound).
            pes.write(((2 /*AAC LC*/ - 1) << 6)
                    | (rateIdx << 2)
                    | (channels >> 2));
            pes.write(((channels & 0x3) << 6)
                    | (frameLen >> 11));
            pes.write((frameLen >> 3) & 0xff);
            pes.write(((frameLen & 0x7) << 5) | 0x1f);
            pes.write(0xfc);
            pes.write(aac, 0, aac.length);
            byte[] data = pes.toByteArray();
            int pos = 0;
            boolean first = true;
            while (pos < data.length) {
                byte[] pkt = new byte[188];
                java.util.Arrays.fill(pkt, (byte) 0xff);
                pkt[0] = 0x47;
                pkt[1] = (byte) ((first ? 0x40 : 0)
                        | ((t.pid >> 8) & 0x1f));
                pkt[2] = (byte) (t.pid & 0xff);
                int remaining = data.length - pos;
                if (remaining >= 184) {
                    pkt[3] = (byte) (0x10
                            | (t.continuity & 0x0f));
                    System.arraycopy(data, pos, pkt, 4,
                            184);
                    pos += 184;
                } else {
                    int stuffing = 183 - remaining;
                    pkt[3] = (byte) (0x30
                            | (t.continuity & 0x0f));
                    pkt[4] = (byte) stuffing;
                    if (stuffing > 0) pkt[5] = 0;
                    System.arraycopy(data, pos, pkt,
                            5 + stuffing, remaining);
                    pos = data.length;
                }
                t.continuity = (t.continuity + 1) & 0x0f;
                out.write(pkt, 0, 188);
                first = false;
            }
        }

        private static int adtsRateIndex(int rate) {
            int[] rates = {96000, 88200, 64000, 48000,
                    44100, 32000, 24000, 22050, 16000,
                    12000, 11025, 8000, 7350};
            for (int i = 0; i < rates.length; i++)
                if (rates[i] == rate) return i;
            return 3; // 48k fallback label
        }

        private static long crc32Mpeg(byte[] d, int off,
                int len) {
            long crc = 0xffffffffL;
            for (int i = off; i < off + len; i++) {
                crc ^= (long) (d[i] & 0xff) << 24;
                for (int k = 0; k < 8; k++)
                    crc = (crc & 0x80000000L) != 0
                            ? ((crc << 1) ^ 0x04c11db7L)
                                    & 0xffffffffL
                            : (crc << 1) & 0xffffffffL;
            }
            return crc;
        }
    }
}
