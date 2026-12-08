#include <jni.h>

#include <algorithm>
#include <memory>
#include <mutex>

#include "pocket_engine.h"

using pocketsound::EqParams;
using pocketsound::PocketEngine;

namespace {

std::mutex gEngineMutex;
std::unique_ptr<PocketEngine> gEngine;  // created once, lives for the process

PocketEngine *engine() {
    std::lock_guard<std::mutex> lock(gEngineMutex);
    if (!gEngine) gEngine = std::make_unique<PocketEngine>();
    return gEngine.get();
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_pocketsound_app_audio_NativeAudioEngine_nativeStart(JNIEnv *, jobject) {
    return engine()->start() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_pocketsound_app_audio_NativeAudioEngine_nativeStop(JNIEnv *, jobject) {
    engine()->stop();
}

JNIEXPORT void JNICALL
Java_com_pocketsound_app_audio_NativeAudioEngine_nativePushPacket(JNIEnv *env, jobject, jbyteArray data,
                                                               jint offset, jint length, jint seq,
                                                               jint flags) {
    if (length <= 0 || length > pocketsound::kMaxPayload || offset < 0) return;
    if (offset + length > env->GetArrayLength(data)) return;
    uint8_t buf[pocketsound::kMaxPayload];
    env->GetByteArrayRegion(data, offset, length, reinterpret_cast<jbyte *>(buf));
    engine()->pushPacket(buf, length, static_cast<uint32_t>(seq), static_cast<uint16_t>(flags));
}

JNIEXPORT void JNICALL
Java_com_pocketsound_app_audio_NativeAudioEngine_nativeSetGamingMode(JNIEnv *, jobject, jboolean enabled) {
    engine()->setGamingMode(enabled == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_pocketsound_app_audio_NativeAudioEngine_nativeSetEq(JNIEnv *env, jobject, jboolean enabled,
                                                          jfloatArray bandGainsDb, jfloat bassBoostDb) {
    EqParams p;
    p.enabled = enabled == JNI_TRUE;
    p.bassBoostDb = bassBoostDb;
    const jsize n = std::min<jsize>(env->GetArrayLength(bandGainsDb), pocketsound::kEqBands);
    env->GetFloatArrayRegion(bandGainsDb, 0, n, p.bandGainDb);
    engine()->setEq(p);
}

JNIEXPORT void JNICALL
Java_com_pocketsound_app_audio_NativeAudioEngine_nativeGetStats(JNIEnv *env, jobject, jdoubleArray out) {
    double stats[pocketsound::kStatCount];
    engine()->getStats(stats, pocketsound::kStatCount);
    const jsize n = std::min<jsize>(env->GetArrayLength(out), pocketsound::kStatCount);
    env->SetDoubleArrayRegion(out, 0, n, stats);
}

} // extern "C"
