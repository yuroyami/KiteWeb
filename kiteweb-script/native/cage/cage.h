/*
 * What the translated engine and the code around it share.
 *
 * A cage is one block of memory whose size is a power of two. The translated code cuts each address to that size, so
 * whatever a page makes the engine do, it reads and writes inside the block only.
 *
 * Copyright the KiteWeb authors. Apache License 2.0.
 */
#ifndef KITEWEB_CAGE_H
#define KITEWEB_CAGE_H
#include <stdint.h>
#include <stddef.h>

typedef struct Cage Cage;
/* The one way out. The kinds below zero are for the cage itself: -1 random bytes, -2 the offset of the time zone. */
typedef int32_t (*CageHost)(void *user, int32_t kind, int32_t a, int32_t b, int32_t c, int32_t d);

enum { TRAP_NONE, TRAP_UNREACHABLE, TRAP_CALL, TRAP_STACK, TRAP_STOPPED, TRAP_BOUNDS, TRAP_DIVISION, TRAP_EXIT };

#ifndef CAGE_API
#define CAGE_API
#endif
/* `size` is the block in bytes, a power of two. Of it, the engine may use `max_pages` pages of 64 KB. */
CAGE_API Cage *kiteweb_cage_new(uint32_t size, uint32_t max_pages, CageHost host, void *user);
CAGE_API void kiteweb_cage_free(Cage *c);
CAGE_API uint8_t *kiteweb_cage_memory(Cage *c);
/* Runs an export. It may use `stack` bytes of the stack of this thread, or less when less is left. */
CAGE_API uint32_t kiteweb_cage_call(Cage *c, int32_t number, uint32_t a0, uint32_t a1, uint32_t a2, uint32_t a3, uint32_t stack);
/* Why the cage died, or 0. A dead cage runs nothing any more. */
CAGE_API int32_t kiteweb_cage_dead(Cage *c);
/* Ends what runs in the cage. Any thread may call it. */
CAGE_API void kiteweb_cage_stop(Cage *c);

typedef uint32_t u32;
typedef uint64_t u64;
#endif
