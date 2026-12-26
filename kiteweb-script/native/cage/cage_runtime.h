/* The instructions of the translated code. Included by the generated file. Apache License 2.0. */

#define LIKELY(x) __builtin_expect(!!(x), 1)
#define UNLIKELY(x) __builtin_expect(!!(x), 0)

typedef struct { u32 type; void (*function)(void); } Entry;

static __attribute__((noreturn, noinline, cold)) void cage_trap(Cage *c, int reason) {
    if (!c->dead) c->dead = reason;
    CAGE_LONGJMP(*c->trap);
}
#define TRAP(reason) cage_trap(c, reason)
#define ENTER uint8_t *const m = c->mem; const u32 k = c->mask; (void)m; (void)k; \
    if (UNLIKELY((uintptr_t)__builtin_frame_address(0) < c->stack_limit)) TRAP(TRAP_STACK);
#define LOOP if (UNLIKELY(c->stop)) TRAP(TRAP_STOPPED);

/* The block has 16 bytes more than the mask can reach, for a wide access at the last address. */
#define ACCESS(name, type) \
    static inline __attribute__((always_inline)) type load##name(const uint8_t *m, u32 k, u32 a) { type v; memcpy(&v, m + (a & k), sizeof v); return v; } \
    static inline __attribute__((always_inline)) void store##name(uint8_t *m, u32 k, u32 a, type v) { memcpy(m + (a & k), &v, sizeof v); }
ACCESS(8, uint8_t) ACCESS(16, uint16_t) ACCESS(32, uint32_t) ACCESS(64, uint64_t) ACCESS(f, float) ACCESS(d, double)

static inline float f32_bits(u32 v) { float r; memcpy(&r, &v, 4); return r; }
static inline double f64_bits(u64 v) { double r; memcpy(&r, &v, 8); return r; }
static inline u32 bits_f32(float v) { u32 r; memcpy(&r, &v, 4); return r; }
static inline u64 bits_f64(double v) { u64 r; memcpy(&r, &v, 8); return r; }
static inline u32 clz32(u32 v) { return v ? (u32)__builtin_clz(v) : 32; }
static inline u32 ctz32(u32 v) { return v ? (u32)__builtin_ctz(v) : 32; }
static inline u64 clz64(u64 v) { return v ? (u64)__builtin_clzll(v) : 64; }
static inline u64 ctz64(u64 v) { return v ? (u64)__builtin_ctzll(v) : 64; }
static inline u32 rotl32(u32 a, u32 b) { b &= 31; return a << b | a >> (-b & 31); }
static inline u32 rotr32(u32 a, u32 b) { b &= 31; return a >> b | a << (-b & 31); }
static inline u64 rotl64(u64 a, u64 b) { b &= 63; return a << b | a >> (-b & 63); }
static inline u64 rotr64(u64 a, u64 b) { b &= 63; return a >> b | a << (-b & 63); }
#define DIVISION(bits, s, u, least) \
    static inline u div_u##bits(Cage *c, u a, u b) { if (UNLIKELY(!b)) TRAP(TRAP_DIVISION); return a / b; } \
    static inline u rem_u##bits(Cage *c, u a, u b) { if (UNLIKELY(!b)) TRAP(TRAP_DIVISION); return a % b; } \
    static inline u div_s##bits(Cage *c, u a, u b) { if (UNLIKELY(!b || (a == (u)least && b == (u)-1))) TRAP(TRAP_DIVISION); return (u)((s)a / (s)b); } \
    static inline u rem_s##bits(Cage *c, u a, u b) { if (UNLIKELY(!b)) TRAP(TRAP_DIVISION); return b == (u)-1 ? 0 : (u)((s)a % (s)b); }
DIVISION(32, int32_t, u32, INT32_LEAST) DIVISION(64, int64_t, u64, INT64_LEAST)

#define SATURATE(name, type, low, high, least, most) static inline type name(double v) { return v != v ? 0 : v <= low ? least : v >= high ? most : (type)v; }
SATURATE(sat_i32, int32_t, -2147483649.0, 2147483648.0, INT32_LEAST, 2147483647)
SATURATE(sat_u32, uint32_t, -1.0, 4294967296.0, 0, 4294967295u)
SATURATE(sat_i64, int64_t, -9223372036854775808.0, 9223372036854775808.0, INT64_LEAST, 9223372036854775807ll)
SATURATE(sat_u64, uint64_t, -1.0, 18446744073709551616.0, 0, 18446744073709551615ull)
#define CUT(name, type, from, low, high) static inline type name(Cage *c, double v) { if (UNLIKELY(!(v > low && v < high))) TRAP(TRAP_BOUNDS); return (type)v; }
CUT(cut_i32, int32_t, double, -2147483649.0, 2147483648.0)
CUT(cut_u32, uint32_t, double, -1.0, 4294967296.0)
CUT(cut_i64, int64_t, double, -9223372036854777856.0, 9223372036854775808.0)
CUT(cut_u64, uint64_t, double, -1.0, 18446744073709551616.0)

static inline float negf(float v) { return -v; }
static inline double neg(double v) { return -v; }
static inline double fmin_wasm(double a, double b) { return a != a || b != b ? NOT_A_NUMBER : a == b ? (__builtin_signbit(a) ? a : b) : a < b ? a : b; }
static inline double fmax_wasm(double a, double b) { return a != a || b != b ? NOT_A_NUMBER : a == b ? (__builtin_signbit(a) ? b : a) : a > b ? a : b; }
static inline float fmin_wasmf(float a, float b) { return (float)fmin_wasm(a, b); }
static inline float fmax_wasmf(float a, float b) { return (float)fmax_wasm(a, b); }

static u32 cage_grow(Cage *c, u32 more) {
    u32 old = c->pages;
    if (more > c->max_pages - old) return (u32)-1;
    c->pages = old + more;
    return old;
}
static void cage_check(Cage *c, u32 at, u32 n) { if (UNLIKELY((u64)at + n > (u64)c->mask + 1)) TRAP(TRAP_BOUNDS); }
static void cage_copy(Cage *c, u32 to, u32 from, u32 n) { cage_check(c, to, n); cage_check(c, from, n); memmove(c->mem + to, c->mem + from, n); }
static void cage_fill(Cage *c, u32 to, u32 value, u32 n) { cage_check(c, to, n); memset(c->mem + to, (int)(value & 255), n); }
