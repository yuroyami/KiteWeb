/*
 * The cage for the JVM and Android. JNI needs a few functions of the table of its environment, whose places are part
 * of the specification of JNI, so no header of a JDK is needed. Apache License 2.0.
 */
#define CAGE_API extern __attribute__((visibility("hidden")))
#include "cage.h"

typedef void *Ref;
typedef const void *const *const *Env; /* JNIEnv* */
typedef const void *const *const *Vm;
typedef union { int32_t i; int64_t j; Ref l; } Value;
#if defined(_WIN32)
#define JNI(type) __declspec(dllexport) type __stdcall
#else
#define JNI(type) __attribute__((visibility("default"))) type
#endif
#define FN(env, place, type) ((type)(*(env))[place])

typedef struct { Env env; Ref host; const void *method; Cage *cage; } User;

static int32_t host(void *user, int32_t kind, int32_t a, int32_t b, int32_t c, int32_t d) {
    User *u = user;
    Env env = u->env;
    Value v[5] = { { .i = kind }, { .i = a }, { .i = b }, { .i = c }, { .i = d } };
    int32_t r = FN(env, 51, int32_t (*)(Env, Ref, const void *, const Value *))(env, u->host, u->method, v); /* CallIntMethodA */
    if (FN(env, 228, uint8_t (*)(Env))(env)) { /* ExceptionCheck. Kotlin catches all, so this is an error of the JVM. */
        FN(env, 17, void (*)(Env))(env); /* ExceptionClear */
        kiteweb_cage_stop(u->cage);
    }
    return r;
}

void *kiteweb_users_new(size_t n);
void kiteweb_users_free(void *p, size_t n);

#define NAME(x) Java_io_github_yuroyami_kiteweb_script_CageNative_##x

JNI(int64_t) NAME(create)(Env env, Ref cls, int32_t size, int32_t pages, Ref target) {
    (void)cls;
    User *u = kiteweb_users_new(sizeof(User));
    if (!u) return 0;
    Ref c = FN(env, 31, Ref (*)(Env, Ref))(env, target); /* GetObjectClass */
    u->method = FN(env, 33, const void *(*)(Env, Ref, const char *, const char *))(env, c, "host", "(IIIII)I"); /* GetMethodID */
    u->host = FN(env, 21, Ref (*)(Env, Ref))(env, target); /* NewGlobalRef */
    u->cage = u->method ? kiteweb_cage_new((uint32_t)size, (uint32_t)pages, host, u) : 0;
    if (!u->cage) {
        FN(env, 22, void (*)(Env, Ref))(env, u->host); /* DeleteGlobalRef */
        kiteweb_users_free(u, sizeof(User));
        return 0;
    }
    return (int64_t)(intptr_t)u;
}
JNI(void) NAME(free)(Env env, Ref cls, int64_t h) {
    (void)cls;
    User *u = (User *)(intptr_t)h;
    kiteweb_cage_free(u->cage);
    FN(env, 22, void (*)(Env, Ref))(env, u->host);
    kiteweb_users_free(u, sizeof(User));
}
JNI(Ref) NAME(memory)(Env env, Ref cls, int64_t h, int64_t size) {
    (void)cls;
    return FN(env, 229, Ref (*)(Env, void *, int64_t))(env, kiteweb_cage_memory(((User *)(intptr_t)h)->cage), size); /* NewDirectByteBuffer */
}
JNI(int32_t) NAME(call)(Env env, Ref cls, int64_t h, int32_t number, int32_t a, int32_t b, int32_t c, int32_t d, int32_t stack) {
    (void)cls;
    User *u = (User *)(intptr_t)h;
    Env before = u->env;
    u->env = env;
    int32_t r = (int32_t)kiteweb_cage_call(u->cage, number, (uint32_t)a, (uint32_t)b, (uint32_t)c, (uint32_t)d, (uint32_t)stack);
    u->env = before;
    return r;
}
JNI(int32_t) NAME(dead)(Env env, Ref cls, int64_t h) { (void)env; (void)cls; return kiteweb_cage_dead(((User *)(intptr_t)h)->cage); }
JNI(void) NAME(stop)(Env env, Ref cls, int64_t h) { (void)env; (void)cls; kiteweb_cage_stop(((User *)(intptr_t)h)->cage); }
