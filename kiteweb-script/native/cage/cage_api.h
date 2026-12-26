/* The outside of the cage: its memory, its imports and the way in. Included at the end of the generated file. Apache License 2.0. */
#define SLACK 65536
/* What the cage never touches at the end of a stack: the JVM keeps guard pages there, and a host call needs room. */
#define RESERVE (200 * 1024)

/* A host call may enter the cage again. When the cage died in there, what waits outside ends as well. */
static int32_t out(Cage *c, int32_t kind, int32_t a, int32_t b, int32_t x, int32_t d) {
    uintptr_t limit = c->stack_limit;
    int32_t r = c->host(c->user, kind, a, b, x, d);
    c->stack_limit = limit;
    if (UNLIKELY(c->dead)) TRAP(c->dead);
    return r;
}
static u32 import_host_call(Cage *c, u32 kind, u32 a, u32 b, u32 x, u32 d) { return (u32)out(c, (int32_t)(kind & 0x7fffffff), (int32_t)a, (int32_t)b, (int32_t)x, (int32_t)d); }
static void import_host_random(Cage *c, u32 at, u32 n) { cage_check(c, at, n); out(c, -1, (int32_t)at, (int32_t)n, 0, 0); }
/* The caller stands a little below this function's frame, so the two agree well enough. */
static u32 import_host_room(Cage *c) {
    uintptr_t now = (uintptr_t)__builtin_frame_address(0);
    return now <= c->stack_limit ? 0 : now - c->stack_limit > 0x7fffffff ? 0x7fffffff : (u32)(now - c->stack_limit);
}
/* Times are cut to a tenth of a millisecond, so a page cannot measure caches with them. */
static double import_host_now(Cage *c, u32 steady) { (void)c; return __builtin_floor(clock_ms((int)steady) * 10.0) / 10.0; }
static u32 import_host_offset(Cage *c, double seconds) { return (u32)out(c, -2, (int32_t)__builtin_floor(seconds / 86400.0), (int32_t)(seconds - __builtin_floor(seconds / 86400.0) * 86400.0), 0, 0); }
/* The C library in the cage thinks that it has files. It has none. */
static u32 import_wasi_snapshot_preview1_fd_close(Cage *c, u32 a) { (void)c; (void)a; return 8; }
static u32 import_wasi_snapshot_preview1_fd_fdstat_get(Cage *c, u32 a, u32 b) { (void)c; (void)a; (void)b; return 8; }
static u32 import_wasi_snapshot_preview1_fd_seek(Cage *c, u32 a, u64 b, u32 d, u32 e) { (void)c; (void)a; (void)b; (void)d; (void)e; return 8; }
static u32 import_wasi_snapshot_preview1_fd_write(Cage *c, u32 a, u32 b, u32 d, u32 e) { (void)c; (void)a; (void)b; (void)d; (void)e; return 8; }
static u32 import_wasi_snapshot_preview1_random_get(Cage *c, u32 a, u32 b) { import_host_random(c, a, b); return 0; }

CAGE_API Cage *kiteweb_cage_new(uint32_t size, uint32_t max_pages, CageHost host, void *user) {
    if (size & (size - 1) || size < 1u << 22 || (u64)max_pages << 16 > size) return 0;
    size_t own = (sizeof(Cage) + 65535) & ~(size_t)65535;
    uint8_t *p = block_new((size_t)size + SLACK);
    if (!p) return 0;
    Cage *c = block_new(own);
    if (!c) { block_free(p, (size_t)size + SLACK); return 0; }
    c->mem = p;
    c->mask = size - 1;
    c->max_pages = max_pages;
    c->host = host;
    c->user = user;
    cage_load(c);
    if (c->pages > max_pages) { kiteweb_cage_free(c); return 0; }
    return c;
}
CAGE_API void kiteweb_cage_free(Cage *c) {
    block_free(c->mem, (size_t)c->mask + 1 + SLACK);
    block_free(c, (sizeof(Cage) + 65535) & ~(size_t)65535);
}
CAGE_API uint8_t *kiteweb_cage_memory(Cage *c) { return c->mem; }
CAGE_API int32_t kiteweb_cage_dead(Cage *c) { return c->dead; }
CAGE_API void kiteweb_cage_stop(Cage *c) { c->stop = 1; }

CAGE_API uint32_t kiteweb_cage_call(Cage *c, int32_t number, uint32_t a0, uint32_t a1, uint32_t a2, uint32_t a3, uint32_t stack) {
    if (c->dead) return 0;
    JumpBuffer here, *before = c->trap;
    uintptr_t limit = c->stack_limit, now = (uintptr_t)__builtin_frame_address(0);
    volatile u32 result = 0;
    c->trap = &here;
    /* A call from inside a host call shares the stack that its caller was given. */
    if (!before) {
        void *thread = stack_thread();
        if (thread != c->thread || !c->thread_end) { c->thread = thread; c->thread_end = stack_end(); }
        uintptr_t end = c->thread_end + RESERVE;
        c->stack_limit = now > stack && now - stack > end ? now - stack : end;
    }
    if (!CAGE_SETJMP(here)) result = cage_export(c, number, a0, a1, a2, a3);
    c->trap = before;
    c->stack_limit = limit;
    return result;
}
/* Room for what the JNI code keeps for a cage. */
CAGE_API void *kiteweb_users_new(size_t n) { return block_new(n); }
CAGE_API void kiteweb_users_free(void *p, size_t n) { block_free(p, n); }
