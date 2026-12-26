/*
 * All that the cage takes from a system. The declarations are written out, so one compiler builds the library for
 * every platform without the headers or the SDK of that platform. Apache License 2.0.
 */
#ifndef KITEWEB_CAGE_SYSTEM_H
#define KITEWEB_CAGE_SYSTEM_H
#include "cage.h"

#define memcpy __builtin_memcpy
#define memmove __builtin_memmove
#define memset __builtin_memset
#define NOT_A_NUMBER __builtin_nan("")
#define INT32_LEAST (-2147483647 - 1)
#define INT64_LEAST (-9223372036854775807ll - 1)

typedef unsigned long ulong_t;
#if defined(_WIN32)
__declspec(dllimport) void *__stdcall VirtualAlloc(void *, size_t, ulong_t, ulong_t);
__declspec(dllimport) int __stdcall VirtualFree(void *, size_t, ulong_t);
__declspec(dllimport) int __stdcall QueryPerformanceFrequency(long long *);
__declspec(dllimport) int __stdcall QueryPerformanceCounter(long long *);
__declspec(dllimport) void __stdcall GetSystemTimeAsFileTime(unsigned long long *);
/* The builtins do not unwind. The frames in between belong to the translated code only. */
__declspec(dllimport) void __stdcall GetCurrentThreadStackLimits(size_t *, size_t *);
typedef void *JumpBuffer[8];
#define CAGE_SETJMP(b) __builtin_setjmp(b)
#define CAGE_LONGJMP(b) __builtin_longjmp(b, 1)
static void *block_new(size_t n) { return VirtualAlloc(0, n, 0x3000, 4); }
static void block_free(void *p, size_t n) { (void)n; VirtualFree(p, 0, 0x8000); }
static double clock_ms(int steady) {
    if (steady) { long long f, t; QueryPerformanceFrequency(&f); QueryPerformanceCounter(&t); return (double)t * 1000.0 / (double)f; }
    unsigned long long t;
    GetSystemTimeAsFileTime(&t);
    return (double)(t - 116444736000000000ull) / 10000.0;
}
/* The bounds are cheap to read here, so they are read each time. */
static void *stack_thread(void) { return 0; }
static uintptr_t stack_end(void) { size_t low, high; GetCurrentThreadStackLimits(&low, &high); return low; }
#else
/* Larger than the jmp_buf of every platform. */
typedef struct { _Alignas(16) uint8_t bytes[1024]; } JumpBuffer;
int _setjmp(void *) __attribute__((returns_twice));
void _longjmp(void *, int) __attribute__((noreturn));
#define CAGE_SETJMP(b) _setjmp(&(b))
#define CAGE_LONGJMP(b) _longjmp(&(b), 1)
struct timespec { long tv_sec, tv_nsec; };
int clock_gettime(int, struct timespec *);
void *mmap(void *, size_t, int, int, int, long);
int munmap(void *, size_t);
/* pthread_t is a pointer or a number of the size of one. */
void *pthread_self(void);
static void *stack_thread(void) { return pthread_self(); }
#if defined(__APPLE__)
void *pthread_get_stackaddr_np(void *);
size_t pthread_get_stacksize_np(void *);
static uintptr_t stack_end(void) { void *t = pthread_self(); return (uintptr_t)pthread_get_stackaddr_np(t) - pthread_get_stacksize_np(t); }
#else
int pthread_getattr_np(void *, void *);
int pthread_attr_getstack(const void *, void **, size_t *);
int pthread_attr_destroy(void *);
static uintptr_t stack_end(void) {
    _Alignas(16) uint8_t attributes[256];
    void *low = 0;
    size_t size = 0;
    if (pthread_getattr_np(pthread_self(), attributes)) return (uintptr_t)__builtin_frame_address(0) - 256 * 1024;
    pthread_attr_getstack(attributes, &low, &size);
    pthread_attr_destroy(attributes);
    return (uintptr_t)low;
}
#endif
#if defined(__APPLE__)
#define ANONYMOUS 0x1002
#define STEADY 6
#else
#define ANONYMOUS 0x22
#define STEADY 1
#endif
static void *block_new(size_t n) { void *p = mmap(0, n, 3, ANONYMOUS, -1, 0); return p == (void *)-1 ? 0 : p; }
static void block_free(void *p, size_t n) { munmap(p, n); }
static double clock_ms(int steady) { struct timespec t; clock_gettime(steady ? STEADY : 0, &t); return (double)t.tv_sec * 1000.0 + (double)t.tv_nsec / 1e6; }
#endif
#endif
