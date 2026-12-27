#include <jni.h>
#include <stdint.h>
#include <string.h>
#include "unishox2.h"
#include "Unishox2.h"

JNIEXPORT jint JNICALL Java_Unishox2_tableBytes(JNIEnv *env, jclass cls) {
    return USX_DATA_BYTES;
}

// Sentinel padding stays outside the packet payload.
JNIEXPORT jbyteArray JNICALL Java_Unishox2_transform(JNIEnv *env, jclass cls,
        jbyteArray data, jboolean encode, jint limit) {
    int n = (*env)->GetArrayLength(env, data);
    if (n > 16384 || (limit != 0 && limit != 200)) {
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalArgumentException"), "oversized input");
        return NULL;
    }
    int cap = limit ? limit : (encode ? 4 * n + 64 : 4800);
    char input[n + 32], output[cap + 32];
    (*env)->GetByteArrayRegion(env, data, 0, n, (jbyte*)input);
    memset(input + n, 0, 32);
    int len = encode ? unishox2_compress(input, n, output, cap, USX_PSET_DFLT)
                     : unishox2_decompress(input, n, output, cap, USX_PSET_DFLT);
    if (limit && len > limit) return NULL;
    if (len < 0 || len > cap) {
        (*env)->ThrowNew(env, (*env)->FindClass(env, "java/lang/IllegalStateException"), "Unishox2 output bound");
        return NULL;
    }
    jbyteArray result = (*env)->NewByteArray(env, len);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, len, (jbyte*)output);
    return result;
}
