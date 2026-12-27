#define ZSTD_STATIC_LINKING_ONLY
#include <zdict.h>
#include <zstd.h>
#include <memory>
#include <vector>
#include "Zstd.h"

struct Context {
    ZSTD_CCtx *encoder = ZSTD_createCCtx();
    ZSTD_DCtx *decoder = ZSTD_createDCtx();
    ZSTD_CDict *encodeDict = nullptr;
    ZSTD_DDict *decodeDict = nullptr;
    unsigned char input[1024], output[1024];
    bool minimal = false;

    ~Context() {
        ZSTD_freeCCtx(encoder);
        ZSTD_freeDCtx(decoder);
        ZSTD_freeCDict(encodeDict);
        ZSTD_freeDDict(decodeDict);
    }
};

static void error(JNIEnv *env, const char *message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}

static jbyteArray array(JNIEnv *env, const unsigned char *src, size_t size) {
    auto bytes = env->NewByteArray(size);
    if (bytes)
        env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte *>(src));
    return bytes;
}

JNIEXPORT jlong JNICALL Java_Zstd_open(JNIEnv *env, jclass, jbyteArray dict, jint level, jboolean minimal) {
    std::unique_ptr<Context> ctx(new (std::nothrow) Context);
    if (!ctx || !ctx->encoder || !ctx->decoder) {
        error(env, "Could not allocate zstd context");
        return 0;
    }

    auto size = env->GetArrayLength(dict);
    auto bytes = env->GetByteArrayElements(dict, nullptr);
    if (!bytes) return 0;
    ctx->encodeDict = ZSTD_createCDict(bytes, size, level);
    ctx->decodeDict = ZSTD_createDDict(bytes, size);
    env->ReleaseByteArrayElements(dict, bytes, JNI_ABORT);
    if (!ctx->encodeDict || !ctx->decodeDict) {
        error(env, "Invalid zstd dictionary");
        return 0;
    }

    if (minimal) {
        // The channel supplies the packet boundary and dictionary out of band.
        ctx->minimal = true;
        for (size_t status : {
                ZSTD_CCtx_refCDict(ctx->encoder, ctx->encodeDict),
                ZSTD_CCtx_setParameter(ctx->encoder, ZSTD_c_format, ZSTD_f_zstd1_magicless),
                ZSTD_CCtx_setParameter(ctx->encoder, ZSTD_c_contentSizeFlag, 0),
                ZSTD_CCtx_setParameter(ctx->encoder, ZSTD_c_dictIDFlag, 0),
                ZSTD_CCtx_setParameter(ctx->encoder, ZSTD_c_checksumFlag, 0),
                ZSTD_DCtx_setParameter(ctx->decoder, ZSTD_d_format, ZSTD_f_zstd1_magicless),
                ZSTD_DCtx_refDDict(ctx->decoder, ctx->decodeDict)}) {
            if (ZSTD_isError(status)) {
                error(env, ZSTD_getErrorName(status));
                return 0;
            }
        }
    }
    return reinterpret_cast<jlong>(ctx.release());
}

JNIEXPORT void JNICALL Java_Zstd_destroy(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<Context *>(handle);
}

JNIEXPORT jlong JNICALL Java_Zstd_size(JNIEnv *, jclass, jlong handle) {
    auto ctx = reinterpret_cast<Context *>(handle);
    if (!ctx) return 0;
    return sizeof(Context) + ZSTD_sizeof_CDict(ctx->encodeDict) + ZSTD_sizeof_DDict(ctx->decodeDict)
            + ZSTD_sizeof_CCtx(ctx->encoder) + ZSTD_sizeof_DCtx(ctx->decoder);
}

JNIEXPORT jbyteArray JNICALL Java_Zstd_transform(JNIEnv *env, jclass, jlong handle, jbyteArray data,
                                                jboolean encode, jboolean extended) {
    auto ctx = reinterpret_cast<Context *>(handle);
    size_t size = env->GetArrayLength(data);
    constexpr size_t limit = 8192;
    if (!ctx || size > limit) {
        error(env, "Closed context or oversized packet");
        return nullptr;
    }

    // Capacity probes can exceed the reusable buffers for short messages.
    auto src = ctx->input;
    auto dst = ctx->output;
    size_t capacity = sizeof(ctx->output);
    std::unique_ptr<unsigned char[]> large;
    if (extended || size > sizeof(ctx->input) || (encode && ZSTD_compressBound(size) > capacity)) {
        large.reset(new (std::nothrow) unsigned char[2 * limit]);
        if (!large) {
            error(env, "Could not allocate zstd buffers");
            return nullptr;
        }
        src = large.get();
        dst = src + limit;
        capacity = limit;
    }
    env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte *>(src));
    size_t length;
    if (!ctx->minimal) {
        length = encode
                ? ZSTD_compress_usingCDict(ctx->encoder, dst, capacity, src, size, ctx->encodeDict)
                : ZSTD_decompress_usingDDict(ctx->decoder, dst, capacity, src, size, ctx->decodeDict);
    } else if (encode) {
        length = ZSTD_compress2(ctx->encoder, dst, capacity, src, size);
        if (!ZSTD_isError(length) && (length < 5 || dst[0] != 0)) {
            error(env, "Unexpected optional zstd frame fields");
            return nullptr;
        }
    } else {
        length = ZSTD_decompressDCtx(ctx->decoder, dst, capacity, src, size);
    }
    if (ZSTD_isError(length)) {
        error(env, ZSTD_getErrorName(length));
        return nullptr;
    }
    return array(env, dst, length);
}

JNIEXPORT jbyteArray JNICALL Java_Zstd_train(JNIEnv *env, jclass, jbyteArray data, jintArray lengths,
                                            jint budget) {
    try {
        auto count = env->GetArrayLength(lengths);
        std::vector<jint> input(count);
        env->GetIntArrayRegion(lengths, 0, count, input.data());
        std::vector<size_t> sizes(input.begin(), input.end());
        std::vector<unsigned char> dict(budget);
        auto bytes = env->GetByteArrayElements(data, nullptr);
        if (!bytes) return nullptr;
        auto length = ZDICT_trainFromBuffer(dict.data(), budget, bytes, sizes.data(), count);
        env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
        if (ZDICT_isError(length)) {
            error(env, ZDICT_getErrorName(length));
            return nullptr;
        }
        return array(env, dict.data(), length);
    } catch (const std::exception &e) {
        error(env, e.what());
        return nullptr;
    }
}
