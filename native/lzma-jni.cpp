#include <jni.h>
#include "7zVersion.h"

extern "C"
JNIEXPORT jstring JNICALL
Java_com_angitq_toolbox_core_archive_NativeArchiveBridge_get7zVersionNative(JNIEnv *env, jobject thiz) {
    (void)thiz;
    return env->NewStringUTF(MY_VERSION_NUMBERS);
}
