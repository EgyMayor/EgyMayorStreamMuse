/*
 * EgyMayor Player FFmpeg avformat demux JNI
 * (Ahmed 2027-01-02: do as Shamel, rebuild core;
 * own MKV demux seek slow/sync, mature index/range
 * seek). avformat demux only: matroska/mov/avi/
 * mpegts/mpegps/mp3/aac/flac/ogg/wav. Input is
 * Java HttpURLConnection Range reader via AVIO
 * callbacks: https/UA/referer/redirects stay in
 * Java, one connection, seek = Range reopen.
 * Packets out to existing EgyMayor queues/clock:
 * HW MediaCodec first, FFmpeg audio/SW fallback.
 * No encoders/muxers/network in native.
 */
#include <android/log.h>
#include <jni.h>
#include <stdlib.h>
#include <string>
#include <string.h>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/dict.h>
#include <libavutil/error.h>
#include <libavutil/mem.h>
#include <libavutil/rational.h>
}

#define LOG_TAG "ffmpeg_demux_jni"
#define LOGE(...) \
  ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))

struct DemuxCtx {
  AVFormatContext *fmt;
  AVIOContext *avio;
  unsigned char *avioBuf;
  AVPacket *pkt;
  JavaVM *vm;
  jobject reader;  // global ref, FfmpegDemux.Reader
  jmethodID readM, seekM, sizeM;
  bool abort;
  int64_t pktPtsUs;
  int pktStream;
  bool pktKey;
  int64_t durationMs;
};

static JNIEnv *attach(DemuxCtx *c, bool *detach) {
  *detach = false;
  JNIEnv *env = NULL;
  if (c->vm->GetEnv(reinterpret_cast<void **>(&env),
                    JNI_VERSION_1_6) != JNI_OK) {
    if (c->vm->AttachCurrentThread(&env, NULL) != JNI_OK)
      return NULL;
    *detach = true;
  }
  return env;
}

static int avioRead(void *opaque, uint8_t *buf, int size) {
  DemuxCtx *c = reinterpret_cast<DemuxCtx *>(opaque);
  if (c->abort) return AVERROR_EXIT;
  bool detach;
  JNIEnv *env = attach(c, &detach);
  if (!env) return AVERROR(EIO);
  jobject bb = env->NewDirectByteBuffer(buf, size);
  jint n = env->CallIntMethod(c->reader, c->readM, bb, size);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    n = -2;
  }
  env->DeleteLocalRef(bb);
  if (detach) c->vm->DetachCurrentThread();
  if (n == -1) return AVERROR_EOF;
  if (n < 0) return c->abort ? AVERROR_EXIT : AVERROR(EIO);
  if (n == 0) return AVERROR(EAGAIN);
  return n;
}

static int64_t avioSeek(void *opaque, int64_t offset,
                        int whence) {
  DemuxCtx *c = reinterpret_cast<DemuxCtx *>(opaque);
  if (whence == AVSEEK_SIZE) {
    bool detach;
    JNIEnv *env = attach(c, &detach);
    if (!env) return -1;
    jlong sz = env->CallLongMethod(c->reader, c->sizeM);
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (detach) c->vm->DetachCurrentThread();
    return sz > 0 ? sz : -1;
  }
  if (c->abort) return -1;
  bool detach;
  JNIEnv *env = attach(c, &detach);
  if (!env) return -1;
  jlong r = env->CallLongMethod(c->reader, c->seekM,
                                (jlong)offset, (jint)whence);
  if (env->ExceptionCheck()) {
    env->ExceptionClear();
    r = -1;
  }
  if (detach) c->vm->DetachCurrentThread();
  return r;
}

static int interruptCb(void *opaque) {
  DemuxCtx *c = reinterpret_cast<DemuxCtx *>(opaque);
  return c->abort ? 1 : 0;
}

static DemuxCtx *asCtx(jlong p) {
  return reinterpret_cast<DemuxCtx *>(p);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeOpen(
    JNIEnv *env, jobject thiz, jobject reader,
    jboolean fast) {
  DemuxCtx *c = new DemuxCtx();
  memset(c, 0, sizeof(*c));
  env->GetJavaVM(&c->vm);
  c->reader = env->NewGlobalRef(reader);
  jclass cls = env->GetObjectClass(reader);
  c->readM = env->GetMethodID(
      cls, "read", "(Ljava/nio/ByteBuffer;I)I");
  c->seekM = env->GetMethodID(cls, "seek", "(JI)J");
  c->sizeM = env->GetMethodID(cls, "size", "()J");
  env->DeleteLocalRef(cls);
  if (!c->readM || !c->seekM || !c->sizeM) {
    env->DeleteGlobalRef(c->reader);
    delete c;
    return 0;
  }
  const int bufSize = 262144;  // v237 AVIO
  c->avioBuf = reinterpret_cast<unsigned char *>(
      av_malloc(bufSize));
  c->avio = avio_alloc_context(c->avioBuf, bufSize, 0, c,
                               avioRead, NULL, avioSeek);
  if (!c->avio) {
    av_free(c->avioBuf);
    env->DeleteGlobalRef(c->reader);
    delete c;
    return 0;
  }
  c->avio->seekable = AVIO_SEEKABLE_NORMAL;
  c->fmt = avformat_alloc_context();
  c->fmt->pb = c->avio;
  c->fmt->interrupt_callback.callback = interruptCb;
  c->fmt->interrupt_callback.opaque = c;
  c->fmt->flags |= AVFMT_FLAG_GENPTS;
  // v237 fast seek reopen (same item probed
  // once): no 1MB/2s probe, no find_stream_info
  // packet scan / extra Range opens.
  if (fast) c->fmt->flags |= AVFMT_FLAG_NOBUFFER;
  AVDictionary *opts = NULL;
  av_dict_set(&opts, "analyzeduration",
              fast ? "0" : "2000000", 0);
  av_dict_set(&opts, "probesize",
              fast ? "131072" : "1048576", 0);
  int rc = avformat_open_input(&c->fmt, NULL, NULL, &opts);
  av_dict_free(&opts);
  if (rc < 0) {
    LOGE("open_input rc=%d", rc);
    if (c->fmt) avformat_free_context(c->fmt);
    avio_context_free(&c->avio);
    env->DeleteGlobalRef(c->reader);
    delete c;
    return 0;
  }
  if (!fast) {
    rc = avformat_find_stream_info(c->fmt, NULL);
    if (rc < 0) LOGE("find_stream_info rc=%d", rc);
  }
  c->pkt = av_packet_alloc();
  c->durationMs = c->fmt->duration == AV_NOPTS_VALUE
                      ? 0
                      : c->fmt->duration / 1000;
  return reinterpret_cast<jlong>(c);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeTracks(
    JNIEnv *env, jobject thiz, jlong p) {
  DemuxCtx *c = asCtx(p);
  if (!c || !c->fmt) return env->NewStringUTF("");
  char line[512];
  std::string out;
  for (unsigned i = 0; i < c->fmt->nb_streams; i++) {
    AVStream *st = c->fmt->streams[i];
    AVCodecParameters *par = st->codecpar;
    const char *lang = "";
    AVDictionaryEntry *e =
        av_dict_get(st->metadata, "language", NULL, 0);
    if (e) lang = e->value;
    int def = (st->disposition & AV_DISPOSITION_DEFAULT)
                  ? 1
                  : 0;
    snprintf(line, sizeof(line),
             "%u|%d|%s|%d|%d|%d|%d|%s|%d|%d\n", i,
             (int)par->codec_type,
             avcodec_get_name(par->codec_id), par->width,
             par->height, par->sample_rate,
             par->ch_layout.nb_channels, lang, def,
             par->extradata_size);
    out += line;
  }
  return env->NewStringUTF(out.c_str());
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeExtradata(
    JNIEnv *env, jobject thiz, jlong p, jint idx) {
  DemuxCtx *c = asCtx(p);
  if (!c || !c->fmt || idx < 0 ||
      idx >= (int)c->fmt->nb_streams)
    return NULL;
  AVCodecParameters *par = c->fmt->streams[idx]->codecpar;
  if (!par->extradata || par->extradata_size <= 0)
    return NULL;
  jbyteArray a = env->NewByteArray(par->extradata_size);
  env->SetByteArrayRegion(
      a, 0, par->extradata_size,
      reinterpret_cast<jbyte *>(par->extradata));
  return a;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeDurationMs(
    JNIEnv *env, jobject thiz, jlong p) {
  DemuxCtx *c = asCtx(p);
  return c ? c->durationMs : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeSeek(
    JNIEnv *env, jobject thiz, jlong p, jlong ms) {
  DemuxCtx *c = asCtx(p);
  if (!c || !c->fmt) return JNI_FALSE;
  int64_t ts = ms * 1000;  // AV_TIME_BASE us
  int rc = av_seek_frame(c->fmt, -1, ts,
                         AVSEEK_FLAG_BACKWARD);
  if (rc < 0)
    rc = avformat_seek_file(c->fmt, -1, INT64_MIN, ts,
                            ts, AVSEEK_FLAG_BACKWARD);
  return rc >= 0 ? JNI_TRUE : JNI_FALSE;
}

// Returns packet size, -1 EOF, -2 error/abort.
// Packet bytes copied into direct ByteBuffer.
extern "C" JNIEXPORT jint JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeRead(
    JNIEnv *env, jobject thiz, jlong p, jobject out) {
  DemuxCtx *c = asCtx(p);
  if (!c || !c->fmt || c->abort) return -2;
  av_packet_unref(c->pkt);
  int rc = av_read_frame(c->fmt, c->pkt);
  if (rc == AVERROR_EOF) return -1;
  if (rc < 0) return -2;
  AVStream *st = c->fmt->streams[c->pkt->stream_index];
  int64_t pts = c->pkt->pts != AV_NOPTS_VALUE
                    ? c->pkt->pts
                    : c->pkt->dts;
  c->pktPtsUs =
      pts == AV_NOPTS_VALUE
          ? -1
          : av_rescale_q(pts, st->time_base,
                         AVRational{1, 1000000});
  c->pktStream = c->pkt->stream_index;
  c->pktKey = (c->pkt->flags & AV_PKT_FLAG_KEY) != 0;
  void *dst = env->GetDirectBufferAddress(out);
  jlong cap = env->GetDirectBufferCapacity(out);
  if (!dst || c->pkt->size > cap) return -3;
  memcpy(dst, c->pkt->data, c->pkt->size);
  return c->pkt->size;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativePtsUs(
    JNIEnv *env, jobject thiz, jlong p) {
  DemuxCtx *c = asCtx(p);
  return c ? c->pktPtsUs : -1;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeStream(
    JNIEnv *env, jobject thiz, jlong p) {
  DemuxCtx *c = asCtx(p);
  return c ? c->pktStream : -1;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeKey(
    JNIEnv *env, jobject thiz, jlong p) {
  DemuxCtx *c = asCtx(p);
  return c && c->pktKey ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeAbort(
    JNIEnv *env, jobject thiz, jlong p) {
  DemuxCtx *c = asCtx(p);
  if (c) c->abort = true;
}

extern "C" JNIEXPORT void JNICALL
Java_com_egymayor_muse_FfmpegDemux_nativeClose(
    JNIEnv *env, jobject thiz, jlong p) {
  DemuxCtx *c = asCtx(p);
  if (!c) return;
  c->abort = true;
  if (c->pkt) av_packet_free(&c->pkt);
  if (c->fmt) avformat_close_input(&c->fmt);
  if (c->avio) avio_context_free(&c->avio);
  if (c->reader) env->DeleteGlobalRef(c->reader);
  delete c;
}
