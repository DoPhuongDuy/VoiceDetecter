// Cầu nối JNI cho RNNoise (xiph/rnnoise 0.2, BSD-3, xem rnnoise/COPYING).
// Kotlin: com.example.project_1.separation.RnNoise
#include <jni.h>
#include <stdint.h>
#include "rnnoise.h"

JNIEXPORT jlong JNICALL
Java_com_example_project_11_separation_RnNoise_nativeCreate(JNIEnv *env, jclass cls) {
    return (jlong)(intptr_t)rnnoise_create(NULL);
}

JNIEXPORT void JNICALL
Java_com_example_project_11_separation_RnNoise_nativeDestroy(JNIEnv *env, jclass cls, jlong state) {
    if (state) rnnoise_destroy((DenoiseState *)(intptr_t)state);
}

JNIEXPORT jint JNICALL
Java_com_example_project_11_separation_RnNoise_nativeFrameSize(JNIEnv *env, jclass cls) {
    return rnnoise_get_frame_size();
}

// Xử lý một khung 480 mẫu ở 48 kHz (thang int16). Trả về xác suất có tiếng nói của khung.
JNIEXPORT jfloat JNICALL
Java_com_example_project_11_separation_RnNoise_nativeProcess(
        JNIEnv *env, jclass cls, jlong state, jfloatArray input, jfloatArray output) {
    jfloat *in = (*env)->GetFloatArrayElements(env, input, NULL);
    jfloat *out = (*env)->GetFloatArrayElements(env, output, NULL);
    float vad = rnnoise_process_frame((DenoiseState *)(intptr_t)state, out, in);
    (*env)->ReleaseFloatArrayElements(env, input, in, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, output, out, 0);
    return vad;
}
