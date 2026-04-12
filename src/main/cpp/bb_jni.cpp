// JNI shim for the Barretenberg native static library.
//
// Exposes the three C entry points (bbapi, bbmalloc, bbfree) to Java by
// marshalling Java byte[] arguments into raw buffers, calling the native
// functions, and copying the output back into a fresh Java byte[].
//
// The Barretenberg `bbapi` function follows an in-out pattern: the caller
// passes a pointer to a `uint8_t*` and a pointer to a `size_t` that the
// callee fills with a malloc'd buffer + length. The buffer must be released
// by the caller using libc free() (this matches the reference Rust binding).

#include <jni.h>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <new>

extern "C" {

void bbapi(const uint8_t* input_in,
           size_t input_len_in,
           uint8_t** output_out,
           size_t* output_len_out);

void* bbmalloc(size_t size);

void  bbfree(void* ptr);

}

extern "C" {

JNIEXPORT jbyteArray JNICALL
Java_bb_ultrahonk_BarretenbergNative_nativeBbapi(JNIEnv* env,
                                                 jclass /*clazz*/,
                                                 jbyteArray inputBytes) {
    if (inputBytes == nullptr) {
        env->ThrowNew(env->FindClass("java/lang/NullPointerException"), "input bytes are null");

        return nullptr;
    }

    const jsize inputLen = env->GetArrayLength(inputBytes);

    jbyte* inputData = env->GetByteArrayElements(inputBytes, nullptr);

    if (inputData == nullptr) {
        return nullptr;
    }

    uint8_t* outputPtr = nullptr;

    size_t outputLen = 0;

    try {
        bbapi(reinterpret_cast<const uint8_t*>(inputData),
              static_cast<size_t>(inputLen),
              &outputPtr,
              &outputLen);
    } catch (const std::exception& ex) {
        env->ReleaseByteArrayElements(inputBytes, inputData, JNI_ABORT);

        if (outputPtr != nullptr) {
            std::free(outputPtr);
        }

        env->ThrowNew(env->FindClass("java/lang/RuntimeException"), ex.what());

        return nullptr;
    } catch (...) {
        env->ReleaseByteArrayElements(inputBytes, inputData, JNI_ABORT);

        if (outputPtr != nullptr) {
            std::free(outputPtr);
        }

        env->ThrowNew(env->FindClass("java/lang/RuntimeException"), "bbapi threw a non-std exception");

        return nullptr;
    }

    env->ReleaseByteArrayElements(inputBytes, inputData, JNI_ABORT);

    if (outputPtr == nullptr || outputLen == 0) {
        return env->NewByteArray(0);
    }

    jbyteArray result = env->NewByteArray(static_cast<jsize>(outputLen));

    if (result == nullptr) {
        std::free(outputPtr);

        return nullptr;
    }

    env->SetByteArrayRegion(result, 0, static_cast<jsize>(outputLen),
                            reinterpret_cast<const jbyte*>(outputPtr));

    std::free(outputPtr);

    return result;
}

JNIEXPORT jlong JNICALL
Java_bb_ultrahonk_BarretenbergNative_nativeBbmalloc(JNIEnv* /*env*/,
                                                    jclass /*clazz*/,
                                                    jlong size) {
    if (size <= 0) {
        return 0;
    }

    void* ptr = bbmalloc(static_cast<size_t>(size));

    return reinterpret_cast<jlong>(ptr);
}

JNIEXPORT void JNICALL
Java_bb_ultrahonk_BarretenbergNative_nativeBbfree(JNIEnv* /*env*/,
                                                  jclass /*clazz*/,
                                                  jlong ptr) {
    if (ptr == 0) {
        return;
    }

    bbfree(reinterpret_cast<void*>(ptr));
}

}
