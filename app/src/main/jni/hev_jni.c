#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#define LOG_TAG "HevJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

// GCC/Clang atomic builtins keep this compatible with the NDK toolchain.
static volatile int g_tunnel_threads = 0;

extern int hev_socks5_tunnel_main(const char *config_path, int tun_fd);

struct tunnel_ctx {
    char *config_path;
    int tun_fd;
};

static void *tunnel_thread(void *arg) {
    struct tunnel_ctx *ctx = (struct tunnel_ctx *)arg;
    LOGI("Tunnel thread started, config=%s, tun_fd=%d", ctx->config_path, ctx->tun_fd);
    int ret = hev_socks5_tunnel_main(ctx->config_path, ctx->tun_fd);
    LOGI("hev_socks5_tunnel_main returned %d", ret);
    __sync_sub_and_fetch(&g_tunnel_threads, 1);
    free(ctx->config_path);
    free(ctx);
    return NULL;
}

JNIEXPORT jint JNICALL
Java_com_example_myvpn_HevBridge_startTunnel(JNIEnv *env, jobject thiz, jint tun_fd, jstring config_path) {
    const char *path = (*env)->GetStringUTFChars(env, config_path, NULL);
    if (!path) return -1;

    struct tunnel_ctx *ctx = (struct tunnel_ctx *)malloc(sizeof(struct tunnel_ctx));
    if (!ctx) {
        (*env)->ReleaseStringUTFChars(env, config_path, path);
        return -2;
    }
    ctx->config_path = strdup(path);
    ctx->tun_fd = tun_fd;
    (*env)->ReleaseStringUTFChars(env, config_path, path);

    pthread_t tid;
    __sync_add_and_fetch(&g_tunnel_threads, 1);
    if (pthread_create(&tid, NULL, tunnel_thread, ctx) != 0) {
        __sync_sub_and_fetch(&g_tunnel_threads, 1);
        free(ctx->config_path);
        free(ctx);
        return -3;
    }
    pthread_detach(tid);
    return 0;
}

JNIEXPORT jboolean JNICALL
Java_com_example_myvpn_HevBridge_isTunnelRunning(JNIEnv *env, jobject thiz) {
    return (__sync_add_and_fetch(&g_tunnel_threads, 0) > 0) ? JNI_TRUE : JNI_FALSE;
}
