#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

extern int hev_socks5_tunnel_main(const char *config_path, int tun_fd);

struct tunnel_ctx {
    char *config_path;
    int tun_fd;
};

static void *tunnel_thread(void *arg) {
    struct tunnel_ctx *ctx = (struct tunnel_ctx *)arg;
    hev_socks5_tunnel_main(ctx->config_path, ctx->tun_fd);
    free(ctx->config_path);
    free(ctx);
    return NULL;
}

JNIEXPORT jint JNICALL
Java_com_example_myvpn_HevBridge_startTunnel(JNIEnv *env, jclass clazz, jint tun_fd, jstring config_path) {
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
    if (pthread_create(&tid, NULL, tunnel_thread, ctx) != 0) {
        free(ctx->config_path);
        free(ctx);
        return -3;
    }
    pthread_detach(tid);
    return 0;
}
