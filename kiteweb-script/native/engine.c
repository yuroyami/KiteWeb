/*
 * The script engine as it runs inside the cage: QuickJS-ng, and the small piece of C that stands between it and
 * Kotlin. This file is compiled to WebAssembly only. What leaves the cage goes through the five imports below.
 *
 * Kotlin describes the interfaces of the web (kw_table), and this code reads the tables: it makes the prototypes,
 * checks and converts arguments, and asks Kotlin for the behaviour of a member by its number.
 *
 * Copyright the KiteWeb authors. Apache License 2.0.
 */

/* While this is set, compiling a module does not look for the modules that it imports. Kotlin loads them first. */
static int kw_defer_resolve;
/* How many bytes of the real stack the cage may still use. */
__attribute__((import_module("host"), import_name("room"))) int host_room(void);

#include "quickjs/quickjs.c"
#include "quickjs/dtoa.c"
#undef malloc
#undef free
#undef realloc

#define KW_IMPORT(name) __attribute__((import_module("host"), import_name(#name)))
#define KW_EXPORT(name) __attribute__((export_name(#name)))

KW_IMPORT(call) int32_t host_call(int32_t kind, int32_t a, int32_t b, int32_t c, int32_t d);
KW_IMPORT(now) double host_now(int32_t monotonic);
KW_IMPORT(offset) int32_t host_offset(double time);
KW_IMPORT(random) void host_random(int32_t ptr, int32_t len);

/* The kinds of host_call. Border.kt has the same list. */
enum { H_MEMBER = 1, H_FINALIZE, H_TREE_GONE, H_INTERRUPT, H_REJECTION, H_IMPORT, H_RESOLVE, H_META };

/* The kinds of a value on its way through the border. Border.kt has the same list. */
enum { T_UNDEFINED, T_NULL, T_BOOL, T_INT, T_NUMBER, T_LATIN1, T_UTF16, T_HOST, T_HANDLE, T_LIST, T_BYTES, T_JSON, T_THROW, T_ERROR, T_EXCEPTION, T_MISSING };

typedef struct { int32_t tag, aux; union { double d; struct { uint32_t p, n; }; int64_t i; }; } Slot;

typedef struct { uint8_t kind; char *name; uint8_t flags, required; const uint8_t *types; uint8_t types_len; uint16_t iface; int32_t setter; const char *constant_or_alias; double constant; JSAtom atom; } Member;
enum { M_ATTRIBUTE = 1, M_METHOD, M_CONSTANT, M_STATIC_METHOD, M_STATIC_ATTRIBUTE, M_ALIAS, M_SETTER, M_STRINGIFIER, M_HANDLER };
enum { MF_UNFORGEABLE = 1, MF_SYMBOL = 2, MF_LENIENT = 4, MF_HIDDEN = 8, MF_PROMISE = 16, MF_REPLACEABLE = 32 };

typedef struct {
    char *name;
    int32_t parent;
    uint16_t flags;
    int32_t constructor, first, count;
    /* The members that answer for obj[0], obj.length, obj.name and so on, or -1. */
    int32_t length, index_get, index_set, name_get, name_set, name_delete, name_list;
} Interface;
enum { F_NO_OBJECT = 1, F_ITERABLE = 2, F_GLOBAL = 4, F_NAMESPACE = 8, F_OVERRIDES = 16, F_CALLABLE = 32, F_HIDDEN_NAMES = 64, F_NEW_TARGET = 128, F_OWN_MEMBERS = 256 };

typedef struct {
    JSContext *ctx;
    uint32_t window; /* the number of its window in Kotlin */
    int32_t global_iface;
    int is_open; /* Kotlin still uses it */
    JSValue *protos, *constructors;
    JSValue thrower; /* makes a DOMException from a name and a message */
    JSValue handler; /* reads and writes the on... attributes */
    JSValue extra; /* what the prelude keeps for the global object */
    JSValue guard; /* says whether the page may make code from a text, or undefined */
} Realm;

/* A script object that stands for an object in Kotlin. */
typedef struct { uint32_t id; uint16_t iface, realm; JSObject *self; JSObject *tree; uint32_t place; uint32_t pins; JSValue extra; } Wrap;

/* What keeps the wrappers of one tree alive together. */
typedef struct Tree { uint32_t number; JSObject *self; JSObject *parent; uint32_t place; JSObject **wraps; uint32_t wraps_n, wraps_cap; JSObject **below; uint32_t below_n, below_cap; } Tree;

static JSRuntime *rt;

static int is_symbol(JSContext *ctx, JSAtom a) { return !__JS_AtomIsTaggedInt(a) && ctx->rt->atom_array[a]->atom_type >= JS_ATOM_TYPE_SYMBOL; }
static Realm *realms;
static uint32_t realms_n;
static Interface *ifaces;
static uint32_t ifaces_n;
static Member *members;
static uint32_t members_n;
static JSClassID wrap_class, exotic_class, callable_class, tree_class, keeper_class;
static JSObject **wraps; /* by number. A weak link. */
static uint32_t wraps_cap;
static JSObject **trees;
static uint32_t trees_cap;
static JSValue *handles;
static uint8_t *handle_state; /* 0 free, 1 kept, 2 ends with the call, 3 was asked to stay */
static uint32_t handles_cap, handles_free;
static Slot io[34];
static uint16_t transfer[32768];
static int ending;

KW_EXPORT(kw_io) Slot *kw_io(void) { return io; }
KW_EXPORT(kw_transfer) void *kw_transfer(void) { return transfer; }
KW_EXPORT(kw_alloc) void *kw_alloc(uint32_t n) { return malloc(n ? n : 1); }
KW_EXPORT(kw_free) void kw_free(void *p) { free(p); }

static JSContext *any_realm(void) { for (uint32_t i = 0; i < realms_n; i++) if (realms[i].ctx) return realms[i].ctx; return NULL; }
static Realm *realm_of(JSContext *ctx) { return JS_GetContextOpaque(ctx); }

/* ---- Handles: numbers for script values that Kotlin holds. ---- */

static int32_t handle_new(JSValue v, int state) {
    if (!handles_free) {
        uint32_t cap = handles_cap ? handles_cap * 2 : 64;
        JSValue *a = realloc(handles, cap * sizeof(JSValue));
        if (!a) { JS_FreeValueRT(rt, v); return 0; }
        handles = a;
        uint8_t *b = realloc(handle_state, cap);
        if (!b) { JS_FreeValueRT(rt, v); return 0; }
        handle_state = b;
        for (uint32_t i = cap; i-- > (handles_cap ? handles_cap : 1);) { handles[i] = JS_MKVAL(JS_TAG_INT, handles_free); handle_state[i] = 0; handles_free = i; }
        handles_cap = cap;
    }
    uint32_t h = handles_free;
    handles_free = JS_VALUE_GET_INT(handles[h]);
    handles[h] = v;
    handle_state[h] = state;
    return h;
}

static JSValueConst handle_get(int32_t h) { return h > 0 && h < (int32_t)handles_cap && handle_state[h] ? handles[h] : JS_UNDEFINED; }

KW_EXPORT(kw_drop) void kw_drop(int32_t h) {
    if (h <= 0 || h >= (int32_t)handles_cap || !handle_state[h]) return;
    JSValue v = handles[h];
    handle_state[h] = 0;
    handles[h] = JS_MKVAL(JS_TAG_INT, handles_free);
    handles_free = h;
    JS_FreeValueRT(rt, v);
}

/* Keeps an argument beyond its call. */
KW_EXPORT(kw_keep) void kw_keep(int32_t h) { if (h > 0 && h < (int32_t)handles_cap && handle_state[h] == 2) handle_state[h] = 3; }

static void handle_end(int32_t h) {
    if (h <= 0) return;
    if (handle_state[h] == 3) handle_state[h] = 1; else if (handle_state[h] == 2) kw_drop(h);
}

/* ---- Wrappers and trees. ---- */

static inline Wrap *wrap_of_obj(JSObject *p) { return p->class_id == wrap_class || p->class_id == exotic_class || p->class_id == callable_class ? p->u.opaque : NULL; }
static inline Tree *tree_of_obj(JSObject *p) { return p->u.opaque; }

/* An empty tree below another one leaves it, so pages that add and remove much do not collect empty trees. */
static void tree_drop_if_empty(JSRuntime *r, JSObject *to) {
    js_dup(JS_MKPTR(JS_TAG_OBJECT, to));
    for (;;) {
        Tree *t = tree_of_obj(to);
        if (t->wraps_n || t->below_n || !t->parent) break;
        JSObject *upper = t->parent;
        Tree *up = tree_of_obj(upper);
        js_dup(JS_MKPTR(JS_TAG_OBJECT, upper));
        JSObject *last = up->below[--up->below_n];
        up->below[t->place] = last;
        tree_of_obj(last)->place = t->place;
        t->parent = NULL;
        JS_FreeValueRT(r, JS_MKPTR(JS_TAG_OBJECT, to)); /* the link from above */
        JS_FreeValueRT(r, JS_MKPTR(JS_TAG_OBJECT, upper)); /* the link to above */
        JS_FreeValueRT(r, JS_MKPTR(JS_TAG_OBJECT, to));
        to = upper;
    }
    JS_FreeValueRT(r, JS_MKPTR(JS_TAG_OBJECT, to));
}

static void tree_remove(JSRuntime *r, Wrap *w) {
    if (!w->tree) return;
    JSObject *to = w->tree;
    Tree *t = tree_of_obj(to);
    JSObject *last = t->wraps[--t->wraps_n];
    t->wraps[w->place] = last;
    ((Wrap *)last->u.opaque)->place = w->place;
    w->tree = NULL;
}

static int tree_add(JSObject *to, JSObject *wo) {
    Tree *t = tree_of_obj(to);
    Wrap *w = wo->u.opaque;
    if (t->wraps_n == t->wraps_cap) {
        uint32_t cap = t->wraps_cap ? t->wraps_cap * 2 : 4;
        JSObject **a = realloc(t->wraps, cap * sizeof(*a));
        if (!a) return -1;
        t->wraps = a;
        t->wraps_cap = cap;
    }
    w->tree = to;
    w->place = t->wraps_n;
    t->wraps[t->wraps_n++] = wo;
    js_dup(JS_MKPTR(JS_TAG_OBJECT, wo));
    js_dup(JS_MKPTR(JS_TAG_OBJECT, to));
    return 0;
}

static JSObject *tree_get(JSContext *ctx, uint32_t number) {
    if (!ctx || number > 1u << 24) return NULL;
    if (number < trees_cap && trees[number]) return trees[number];
    if (number >= trees_cap) {
        uint32_t cap = trees_cap ? trees_cap : 64;
        while (cap <= number) cap *= 2;
        JSObject **a = realloc(trees, cap * sizeof(*a));
        if (!a) return NULL;
        memset(a + trees_cap, 0, (cap - trees_cap) * sizeof(*a));
        trees = a;
        trees_cap = cap;
    }
    Tree *t = calloc(1, sizeof(Tree));
    if (!t) return NULL;
    JSValue v = JS_NewObjectProtoClass(ctx, JS_NULL, tree_class);
    if (JS_IsException(v)) { free(t); return NULL; }
    t->number = number;
    t->self = JS_VALUE_GET_OBJ(v);
    t->self->u.opaque = t;
    trees[number] = t->self;
    return t->self; /* The caller owns one reference. */
}

static void tree_finalizer(JSRuntime *r, JSValueConst v) {
    Tree *t = JS_VALUE_GET_OBJ(v)->u.opaque;
    if (!t) return;
    if (t->number < trees_cap) trees[t->number] = NULL;
    for (uint32_t i = 0; i < t->wraps_n; i++) {
        Wrap *w = t->wraps[i]->u.opaque;
        if (w && w->tree == t->self) w->tree = NULL;
        JS_FreeValueRT(r, JS_MKPTR(JS_TAG_OBJECT, t->wraps[i]));
    }
    for (uint32_t i = 0; i < t->below_n; i++) {
        Tree *b = t->below[i]->u.opaque;
        if (b) b->parent = NULL;
        JS_FreeValueRT(r, JS_MKPTR(JS_TAG_OBJECT, t->below[i]));
    }
    if (t->parent) JS_FreeValueRT(r, JS_MKPTR(JS_TAG_OBJECT, t->parent));
    if (!ending) host_call(H_TREE_GONE, t->number, 0, 0, 0);
    free(t->wraps);
    free(t->below);
    free(t);
    JS_VALUE_GET_OBJ(v)->u.opaque = NULL;
}

static void tree_mark(JSRuntime *r, JSValueConst v, JS_MarkFunc *mark) {
    Tree *t = JS_VALUE_GET_OBJ(v)->u.opaque;
    if (!t) return;
    for (uint32_t i = 0; i < t->wraps_n; i++) JS_MarkValue(r, JS_MKPTR(JS_TAG_OBJECT, t->wraps[i]), mark);
    for (uint32_t i = 0; i < t->below_n; i++) JS_MarkValue(r, JS_MKPTR(JS_TAG_OBJECT, t->below[i]), mark);
    if (t->parent) JS_MarkValue(r, JS_MKPTR(JS_TAG_OBJECT, t->parent), mark);
}

static void wrap_finalizer(JSRuntime *r, JSValueConst v) {
    Wrap *w = JS_VALUE_GET_OBJ(v)->u.opaque;
    if (!w) return;
    if (w->id < wraps_cap && wraps[w->id] == w->self) wraps[w->id] = NULL;
    JS_FreeValueRT(r, w->extra);
    if (w->tree) JS_FreeValueRT(r, JS_MKPTR(JS_TAG_OBJECT, w->tree));
    if (!ending) host_call(H_FINALIZE, w->id, w->iface, 0, 0);
    free(w);
    JS_VALUE_GET_OBJ(v)->u.opaque = NULL;
}

static void wrap_mark(JSRuntime *r, JSValueConst v, JS_MarkFunc *mark) {
    Wrap *w = JS_VALUE_GET_OBJ(v)->u.opaque;
    if (!w) return;
    JS_MarkValue(r, w->extra, mark);
    if (w->tree) JS_MarkValue(r, JS_MKPTR(JS_TAG_OBJECT, w->tree), mark);
}

static JSValue iface_proto(JSContext *ctx, int32_t i);
static void own_members(JSContext *ctx, JSValueConst v, int32_t iface);

/* The wrapper of an object of Kotlin: the one it has, or a new one. */
static uint32_t tree_named(int32_t tree);
static JSValue wrap_get(JSContext *ctx, uint32_t id, uint32_t iface, uint32_t realm, uint32_t tree, JSValueConst proto) {
    if (id < wraps_cap && wraps[id]) return js_dup(JS_MKPTR(JS_TAG_OBJECT, wraps[id]));
    if (iface >= ifaces_n || !id || id > 1u << 24) return JS_ThrowInternalError(ctx, "bad host object");
    for (uint32_t i = 0; i < realms_n; i++) if (realms[i].ctx && realms[i].window == id) return js_dup(realms[i].ctx->global_obj);
    if (realm >= realms_n || !realms[realm].ctx) realm = 0;
    JSContext *home = realms[realm].ctx ? realms[realm].ctx : ctx;
    if (id >= wraps_cap) {
        uint32_t cap = wraps_cap ? wraps_cap : 1024;
        while (cap <= id) cap *= 2;
        JSObject **a = realloc(wraps, cap * sizeof(*a));
        if (!a) return JS_ThrowOutOfMemory(ctx);
        memset(a + wraps_cap, 0, (cap - wraps_cap) * sizeof(*a));
        wraps = a;
        wraps_cap = cap;
    }
    Interface *f = &ifaces[iface];
    int exotic = f->index_get >= 0 || f->name_get >= 0;
    Wrap *w = calloc(1, sizeof(Wrap));
    if (!w) return JS_ThrowOutOfMemory(ctx);
    JSValue p = JS_IsObject(proto) ? js_dup(proto) : iface_proto(home, iface);
    JSValue v = JS_NewObjectProtoClass(home, p, exotic ? f->flags & F_CALLABLE ? callable_class : exotic_class : wrap_class);
    if (f->flags & F_CALLABLE) JS_SetIsHTMLDDA(home, v);
    JS_FreeValue(ctx, p);
    if (JS_IsException(v)) { free(w); return v; }
    w->id = id;
    w->iface = iface;
    w->realm = realm;
    w->extra = JS_UNDEFINED;
    w->self = JS_VALUE_GET_OBJ(v);
    w->self->u.opaque = w;
    wraps[id] = w->self;
    tree = tree_named((int32_t)tree);
    if (tree) {
        int is_new = tree >= trees_cap || !trees[tree];
        JSObject *t = tree_get(ctx, tree);
        if (!t || tree_add(t, w->self)) { JS_FreeValue(ctx, v); return JS_ThrowOutOfMemory(ctx); }
        if (is_new) JS_FreeValue(ctx, JS_MKPTR(JS_TAG_OBJECT, t));
    }
    if (f->flags & F_OWN_MEMBERS) own_members(home, v, iface);
    return v;
}

/* A number below zero names the tree by an object in it. */
static uint32_t tree_named(int32_t tree) {
    if (tree >= 0) return tree;
    uint32_t id = -(uint32_t)tree;
    if (id >= wraps_cap || !wraps[id]) return 0;
    JSObject *t = ((Wrap *)wraps[id]->u.opaque)->tree;
    return t ? tree_of_obj(t)->number : 0;
}

/* The tree `child` now hangs in the tree `parent`. */
KW_EXPORT(kw_tree_join) void kw_tree_join(int32_t child_name, int32_t parent_name) {
    uint32_t child = tree_named(child_name), parent = tree_named(parent_name);
    if (child >= trees_cap || !trees[child] || !parent || child == parent) return;
    if (parent >= trees_cap || !trees[parent]) {
        /* Nothing of the parent has an object yet, and the child alone keeps the tree. */
        JSObject *made = tree_get(any_realm(), parent);
        if (!made) return;
        kw_tree_join(child, parent);
        JS_FreeValueRT(rt, JS_MKPTR(JS_TAG_OBJECT, made));
        return;
    }
    Tree *c = tree_of_obj(trees[child]), *p = tree_of_obj(trees[parent]);
    if (c->parent) return;
    for (Tree *up = p; up; up = up->parent ? tree_of_obj(up->parent) : NULL) if (up == c) return;
    if (p->below_n == p->below_cap) {
        uint32_t cap = p->below_cap ? p->below_cap * 2 : 4;
        JSObject **a = realloc(p->below, cap * sizeof(*a));
        if (!a) return;
        p->below = a;
        p->below_cap = cap;
    }
    c->place = p->below_n;
    c->parent = p->self;
    p->below[p->below_n++] = c->self;
    js_dup(JS_MKPTR(JS_TAG_OBJECT, c->self));
    js_dup(JS_MKPTR(JS_TAG_OBJECT, p->self));
}

/* The `n` wrappers whose numbers stand at `ids` now form the new tree `number`. */
KW_EXPORT(kw_tree_split) void kw_tree_split(uint32_t number, uint32_t *ids, uint32_t n) {
    JSObject *to = NULL;
    if (!realms_n || !n) return;
    for (uint32_t i = 0; i < n; i++) {
        if (ids[i] >= wraps_cap || !wraps[ids[i]]) continue;
        JSObject *wo = wraps[ids[i]];
        Wrap *w = wo->u.opaque;
        JSObject *old = w->tree;
        if (!to) { to = tree_get(any_realm(), number); if (!to) return; }
        js_dup(JS_MKPTR(JS_TAG_OBJECT, wo));
        if (old) {
            tree_remove(rt, w);
            JS_FreeValueRT(rt, JS_MKPTR(JS_TAG_OBJECT, wo)); /* the link from the old tree */
        }
        if (tree_add(to, wo)) return;
        JS_FreeValueRT(rt, JS_MKPTR(JS_TAG_OBJECT, wo));
        if (old) {
            tree_drop_if_empty(rt, old);
            JS_FreeValueRT(rt, JS_MKPTR(JS_TAG_OBJECT, old)); /* the link to the old tree */
        }
    }
    if (to) JS_FreeValueRT(rt, JS_MKPTR(JS_TAG_OBJECT, to));
}

/* Keeps a wrapper alive while something runs for it, such as a request. */
KW_EXPORT(kw_pin) void kw_pin(uint32_t id, int32_t by) {
    if (id >= wraps_cap || !wraps[id]) return;
    JSObject *o = wraps[id];
    Wrap *w = o->u.opaque;
    if (by > 0) { if (!w->pins++) js_dup(JS_MKPTR(JS_TAG_OBJECT, o)); }
    else if (w->pins && !--w->pins) JS_FreeValueRT(rt, JS_MKPTR(JS_TAG_OBJECT, o));
}

KW_EXPORT(kw_has_wrapper) int32_t kw_has_wrapper(uint32_t id) { return id < wraps_cap && wraps[id]; }

/* ---- Values through the border. ---- */

/* Writes a string. The characters stay where they are, so `v` must live until Kotlin has read them. */
static int put_string(JSContext *ctx, Slot *s, JSValue *v) {
    if (JS_VALUE_GET_TAG(*v) == JS_TAG_STRING_ROPE) {
        JSValue flat = js_linearize_string_rope(ctx, *v);
        JS_FreeValue(ctx, *v);
        *v = flat;
        if (JS_IsException(flat)) return -1;
    }
    JSString *p = JS_VALUE_GET_STRING(*v);
    s->tag = p->is_wide_char ? T_UTF16 : T_LATIN1;
    s->p = (uint32_t)(p->is_wide_char ? (void *)str16(p) : (void *)str8(p));
    s->n = p->len;
    return 0;
}

static Wrap *wrap_of(JSContext *ctx, JSValueConst v) { return JS_VALUE_GET_TAG(v) == JS_TAG_OBJECT ? wrap_of_obj(JS_VALUE_GET_OBJ(v)) : NULL; }

/* The number and the interface of a host object. The global object stands for its window. */
static int host_of(JSContext *ctx, JSValueConst v, uint32_t *id, int32_t *iface) {
    Wrap *w = wrap_of(ctx, v);
    if (w) { *id = w->id; *iface = w->iface; return 1; }
    if (JS_VALUE_GET_TAG(v) == JS_TAG_OBJECT)
        for (uint32_t i = 0; i < realms_n; i++)
            if (realms[i].ctx && JS_VALUE_GET_PTR(realms[i].ctx->global_obj) == JS_VALUE_GET_PTR(v)) { *id = realms[i].window; *iface = realms[i].global_iface; return 1; }
    return 0;
}

static int is_a(int32_t iface, int32_t wanted) {
    while (iface >= 0) { if (iface == wanted) return 1; iface = ifaces[iface].parent; }
    return 0;
}

/* Any value, as it is. An object becomes a handle with the state `state`. Takes `*v` over when it makes a handle. */
static int put_any(JSContext *ctx, Slot *s, JSValue *v, int state) {
    uint32_t id; int32_t iface;
    s->aux = 0;
    switch (JS_VALUE_GET_NORM_TAG(*v)) {
    case JS_TAG_UNDEFINED: s->tag = T_UNDEFINED; return 0;
    case JS_TAG_NULL: s->tag = T_NULL; return 0;
    case JS_TAG_BOOL: s->tag = T_BOOL; s->i = JS_VALUE_GET_BOOL(*v); return 0;
    case JS_TAG_INT: s->tag = T_INT; s->i = JS_VALUE_GET_INT(*v); return 0;
    case JS_TAG_FLOAT64: s->tag = T_NUMBER; s->d = JS_VALUE_GET_FLOAT64(*v); return 0;
    case JS_TAG_STRING: case JS_TAG_STRING_ROPE: return put_string(ctx, s, v);
    default:
        if (host_of(ctx, *v, &id, &iface)) { s->tag = T_HOST; s->aux = iface; s->i = id; return 0; }
        s->tag = T_HANDLE;
        s->aux = JS_IsFunction(ctx, *v);
        s->i = handle_new(*v, state);
        *v = JS_UNDEFINED;
        return s->i ? 0 : -1;
    }
}

static JSValue get_string(JSContext *ctx, Slot *s) {
    JSValue v = s->tag == T_LATIN1 ? js_new_string8_len(ctx, (const char *)s->p, s->n) : js_new_string16_len(ctx, (const uint16_t *)s->p, s->n);
    if (s->aux) free((void *)s->p);
    return v;
}

/* Reads a value that Kotlin wrote. */
static JSValue get(JSContext *ctx, Slot *s) {
    switch (s->tag) {
    case T_NULL: return JS_NULL;
    case T_BOOL: return JS_NewBool(ctx, s->i != 0);
    case T_INT: return JS_NewInt32(ctx, (int32_t)s->i);
    case T_NUMBER: return JS_NewFloat64(ctx, s->d);
    case T_LATIN1: case T_UTF16: return get_string(ctx, s);
    case T_HOST: return wrap_get(ctx, (uint32_t)s->p, s->aux & 0xffff, (uint32_t)s->aux >> 16, s->n, JS_UNDEFINED);
    case T_HANDLE: return js_dup(handle_get((int32_t)s->i));
    case T_LIST: {
        uint32_t n = s->n;
        Slot *items = (Slot *)s->p;
        JSValue a = JS_NewArray(ctx);
        for (uint32_t i = 0; i < n; i++) {
            JSValue v = get(ctx, &items[i]);
            if (!JS_IsException(a) && !JS_IsException(v)) JS_DefinePropertyValueUint32(ctx, a, i, v, JS_PROP_C_W_E);
        }
        free(items);
        return a;
    }
    case T_BYTES: { JSValue v = JS_NewArrayBufferCopy(ctx, (const uint8_t *)s->p, s->n); if (s->aux) free((void *)s->p); return v; }
    case T_JSON: {
        JSValue v = get_string(ctx, &(Slot){ .tag = s->tag == T_JSON && s->aux >> 1 ? T_UTF16 : T_LATIN1, .aux = s->aux & 1, .p = s->p, .n = s->n });
        const char *c = JS_ToCString(ctx, v);
        JSValue r = c ? JS_ParseJSON(ctx, c, strlen(c), "<json>") : JS_EXCEPTION;
        JS_FreeCString(ctx, c);
        JS_FreeValue(ctx, v);
        return r;
    }
    default: return JS_UNDEFINED;
    }
}

/* The two texts of an error stand in s[0] and s[1]. */
static JSValue throw_slots(JSContext *ctx, Slot *s, int dom) {
    s[0].tag = s[0].tag == T_ERROR || s[0].tag == T_THROW ? T_LATIN1 : s[0].tag;
    JSValue name = get_string(ctx, &s[0]), text = get_string(ctx, &s[1]), error = JS_UNDEFINED;
    const char *n = JS_ToCString(ctx, name);
    if (n && !strcmp(n, "TypeError")) {
        const char *t = JS_ToCString(ctx, text);
        JS_ThrowTypeError(ctx, "%s", t ? t : "");
        JS_FreeCString(ctx, t);
    } else if (n && !strcmp(n, "RangeError")) {
        const char *t = JS_ToCString(ctx, text);
        JS_ThrowRangeError(ctx, "%s", t ? t : "");
        JS_FreeCString(ctx, t);
    } else {
        JSValueConst args[2] = { text, name };
        error = JS_Call(ctx, realm_of(ctx)->thrower, JS_UNDEFINED, 2, args);
        if (!JS_IsException(error)) JS_Throw(ctx, error);
    }
    JS_FreeCString(ctx, n);
    JS_FreeValue(ctx, name);
    JS_FreeValue(ctx, text);
    return JS_EXCEPTION;
}

/* ---- Arguments, by the types in the table. ---- */

#define MAX_ARGS 32

typedef struct { const uint8_t *at, *end; } Types;

/* Converts one argument by the next type of `t`. */
static int put_typed(JSContext *ctx, Slot *s, JSValue *v, Types *t, Member *m, int index) {
    int nullable = 0;
    if (t->at < t->end && *t->at == '?') { nullable = 1; t->at++; }
    uint8_t type = t->at < t->end ? *t->at++ : 'a';
    int32_t wanted = -1;
    if (type == 'o' || type == 'w') { wanted = t->at[0] | t->at[1] << 8; t->at += 2; }
    s->aux = 0;
    if (nullable && (JS_IsNull(*v) || JS_IsUndefined(*v))) { s->tag = T_NULL; return 0; }
    JSValue c;
    switch (type) {
    case 'S': case 'U': case 'B': case 'N': string:
        if (type == 'N' && JS_IsNull(*v)) c = js_new_string8_len(ctx, "", 0);
        else if (JS_VALUE_GET_TAG(*v) == JS_TAG_STRING) return put_string(ctx, s, v);
        else c = JS_ToString(ctx, *v);
        if (JS_IsException(c)) return -1;
        JS_FreeValue(ctx, *v);
        *v = c;
        return put_string(ctx, s, v);
    case 'b': s->tag = T_BOOL; s->i = JS_ToBool(ctx, *v); return 0;
    case 'i': { int32_t n; if (JS_ToInt32(ctx, &n, *v)) return -1; s->tag = T_INT; s->i = n; return 0; }
    case 'u': { uint32_t n; if (JS_ToUint32(ctx, &n, *v)) return -1; s->tag = T_NUMBER; s->d = n; return 0; }
    case 'h': { uint32_t n; if (JS_ToUint32(ctx, &n, *v)) return -1; s->tag = T_INT; s->i = n & 0xffff; return 0; }
    case 'j': { int32_t n; if (JS_ToInt32(ctx, &n, *v)) return -1; s->tag = T_INT; s->i = (int16_t)n; return 0; }
    case 'y': { int32_t n; if (JS_ToInt32(ctx, &n, *v)) return -1; s->tag = T_INT; s->i = n & 0xff; return 0; }
    case 'l': { int64_t n; if (JS_ToInt64(ctx, &n, *v)) return -1; s->tag = T_NUMBER; s->d = (double)n; return 0; }
    case 'd': case 'f':
        s->tag = T_NUMBER;
        if (JS_ToFloat64(ctx, &s->d, *v)) return -1;
        if (type == 'd' && !isfinite(s->d)) { JS_ThrowTypeError(ctx, "The provided double value is non-finite."); return -1; }
        return 0;
    case 'c': case 'C':
        if (type == 'c' ? !JS_IsFunction(ctx, *v) : !JS_IsObject(*v)) {
            JS_ThrowTypeError(ctx, "Failed to execute '%s': parameter %d is not %s.", m->name, index + 1, type == 'c' ? "a function" : "an object");
            return -1;
        }
        return put_any(ctx, s, v, 2);
    case 'D':
        if (JS_IsUndefined(*v) || JS_IsNull(*v)) { s->tag = T_UNDEFINED; return 0; }
        if (!JS_IsObject(*v)) { JS_ThrowTypeError(ctx, "Failed to execute '%s': parameter %d is not an object.", m->name, index + 1); return -1; }
        return put_any(ctx, s, v, 2);
    case 'z': {
        size_t n; uint8_t *p;
        if (JS_VALUE_GET_TAG(*v) == JS_TAG_OBJECT) {
            JSObject *o = JS_VALUE_GET_OBJ(*v);
            p = NULL; n = 0;
            if (o->class_id == JS_CLASS_ARRAY_BUFFER || o->class_id == JS_CLASS_SHARED_ARRAY_BUFFER) {
                p = JS_GetArrayBuffer(ctx, &n, *v);
                if (!p && n == 0) { JSValue e = JS_GetException(ctx); JS_FreeValue(ctx, e); }
                s->tag = T_BYTES; s->p = (uint32_t)p; s->n = p ? n : 0; return 0;
            }
            if (is_typed_array(o->class_id) || o->class_id == JS_CLASS_DATAVIEW) {
                JSTypedArray *ta = o->u.typed_array;
                JSArrayBuffer *ab = ta->buffer->u.array_buffer;
                uint32_t off = ta->offset, len = 0;
                if (!ab->detached && off <= ab->byte_length) { len = ta->track_rab ? ab->byte_length - off : ta->length; if (len > ab->byte_length - off) len = ab->byte_length - off; }
                s->tag = T_BYTES; s->p = (uint32_t)(ab->data ? ab->data + off : NULL); s->n = ab->data ? len : 0;
                return 0;
            }
        }
        return put_any(ctx, s, v, 2);
    }
    case 'w': case 'o': {
        uint32_t id; int32_t iface;
        if (host_of(ctx, *v, &id, &iface) && is_a(iface, wanted)) { s->tag = T_HOST; s->aux = iface; s->i = id; return 0; }
        if (type == 'w') goto string;
        JS_ThrowTypeError(ctx, "Failed to execute '%s' on '%s': parameter %d is not of type '%s'.", m->name, ifaces[m->iface].name, index + 1, ifaces[wanted].name);
        return -1;
    }
    default: return put_any(ctx, s, v, 2);
    }
}

/* Calls the member `number` for the object `id`, with the arguments converted by the table. */
static JSValue invoke(JSContext *ctx, int32_t number, uint32_t id, int argc, JSValueConst *argv) {
    Member *m = &members[number];
    Slot slots[MAX_ARGS + 2];
    JSValue held[MAX_ARGS];
    int32_t made[MAX_ARGS]; /* the handles that end with this call */
    Types t = { m->types, m->types + m->types_len };
    int n = 0, optional = 0;
    JSValue result = JS_EXCEPTION;
    if (argc < m->required) return JS_ThrowTypeError(ctx, "Failed to execute '%s' on '%s': %d argument%s required, but only %d present.", m->name, ifaces[m->iface].name, m->required, m->required == 1 ? "" : "s", argc);
    if (js_check_stack_overflow(ctx->rt, sizeof(slots) + sizeof(held))) return JS_ThrowStackOverflow(ctx);
    const uint8_t *variadic = NULL;
    while (n < argc && n < MAX_ARGS && (t.at < t.end || variadic)) {
        if (!variadic && *t.at == '!') { optional = 1; t.at++; continue; }
        if (!variadic && *t.at == '*') { t.at++; variadic = t.at; }
        if (variadic) t.at = variadic;
        held[n] = js_dup(argv[n]);
        made[n] = 0;
        if (optional && !variadic && JS_IsUndefined(argv[n])) {
            /* An optional argument that is undefined is missing. */
            if (*t.at == '?') t.at++;
            uint8_t c = *t.at++;
            if (c == 'o' || c == 'w') t.at += 2;
            slots[n].tag = T_MISSING; slots[n].aux = 0;
        } else {
            slots[n].i = 0;
            if (put_typed(ctx, &slots[n], &held[n], &t, m, n)) { n++; goto end; }
            if (slots[n].tag == T_HANDLE) made[n] = (int32_t)slots[n].i;
        }
        n++;
    }
    {
        int32_t status = host_call(H_MEMBER, number, id, (int32_t)slots, n | (int32_t)(realm_of(ctx) - realms) << 8);
        if (status == 0) result = get(ctx, &slots[0]);
        else if (status == 1) { throw_slots(ctx, slots, 1); }
        else if (status == 2) { JSValue e = js_dup(handle_get((int32_t)slots[0].i)); kw_drop((int32_t)slots[0].i); JS_Throw(ctx, e); }
        else if (status == 3) result = id < wraps_cap && wraps[id] ? js_dup(JS_MKPTR(JS_TAG_OBJECT, wraps[id])) : JS_UNDEFINED;
    }
end:
    for (int i = 0; i < n; i++) {
        handle_end(made[i]);
        JS_FreeValue(ctx, held[i]);
    }
    return result;
}

/* The object of `this`, or -1 after a TypeError. */
static int this_id(JSContext *ctx, JSValueConst this_val, Member *m, uint32_t *id) {
    int32_t iface;
    if (JS_IsUndefined(this_val) || JS_IsNull(this_val)) this_val = ctx->global_obj;
    if (host_of(ctx, this_val, id, &iface) && is_a(iface, m->iface)) return 0;
    if (m->flags & MF_LENIENT) return 1;
    JS_ThrowTypeError(ctx, "Illegal invocation");
    return -1;
}

static JSValue web_method(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv, int magic) {
    uint32_t id = 0;
    int e = this_id(ctx, this_val, &members[magic], &id);
    JSValue r = e ? (e < 0 ? JS_EXCEPTION : JS_UNDEFINED) : invoke(ctx, magic, id, argc, argv);
    if (JS_IsException(r) && members[magic].flags & MF_PROMISE && !JS_IsUncatchableError(ctx->rt->current_exception)) {
        /* A method that gives a promise never throws. */
        JSValue functions[2], error = JS_GetException(ctx), promise = JS_NewPromiseCapability(ctx, functions);
        if (!JS_IsException(promise)) {
            JS_FreeValue(ctx, JS_Call(ctx, functions[1], JS_UNDEFINED, 1, vc(&error)));
            JS_FreeValue(ctx, functions[0]);
            JS_FreeValue(ctx, functions[1]);
        }
        JS_FreeValue(ctx, error);
        return promise;
    }
    return r;
}
/* An attribute that a script may cover with a value of its own. */
static JSValue web_replace(JSContext *ctx, JSValueConst this_val, JSValueConst v, int magic) {
    uint32_t id;
    int e = this_id(ctx, this_val, &members[magic], &id);
    if (e) return e < 0 ? JS_EXCEPTION : JS_UNDEFINED;
    JSValueConst on = JS_IsObject(this_val) ? this_val : (JSValueConst)ctx->global_obj;
    return JS_DefinePropertyValueStr(ctx, on, members[magic].name, js_dup(v), JS_PROP_C_W_E) < 0 ? JS_EXCEPTION : JS_UNDEFINED;
}
static JSValue web_static(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv, int magic) { return invoke(ctx, magic, 0, argc, argv); }
static JSValue web_getter(JSContext *ctx, JSValueConst this_val, int magic) { return web_method(ctx, this_val, 0, NULL, magic); }
static JSValue web_setter(JSContext *ctx, JSValueConst this_val, JSValueConst v, int magic) {
    JSValue r = web_method(ctx, this_val, 1, &v, magic);
    if (JS_IsException(r)) return r;
    JS_FreeValue(ctx, r);
    return JS_UNDEFINED;
}
/* An on... attribute: the prelude keeps its value. */
static JSValue web_handler(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst v, int magic) {
    uint32_t id = 0;
    int e = this_id(ctx, this_val, &members[magic], &id);
    if (e) return e < 0 ? JS_EXCEPTION : JS_UNDEFINED;
    JSValue name = JS_NewString(ctx, members[magic].name);
    JSValueConst args[3] = { JS_IsObject(this_val) ? this_val : (JSValueConst)ctx->global_obj, name, v };
    JSValue r = JS_Call(ctx, realm_of(ctx)->handler, JS_UNDEFINED, argc, args);
    JS_FreeValue(ctx, name);
    return r;
}
static JSValue web_handler_get(JSContext *ctx, JSValueConst this_val, int magic) { return web_handler(ctx, this_val, 2, JS_UNDEFINED, magic); }
static JSValue web_handler_set(JSContext *ctx, JSValueConst this_val, JSValueConst v, int magic) { return web_handler(ctx, this_val, 3, v, magic); }
static JSValue web_static_getter(JSContext *ctx, JSValueConst this_val, int magic) { return invoke(ctx, magic, 0, 0, NULL); }
static JSValue web_static_setter(JSContext *ctx, JSValueConst this_val, JSValueConst v, int magic) { return invoke(ctx, magic, 0, 1, &v); }

/* `new X(...)`. Kotlin answers with a host object. The prototype comes from new.target. */
static JSValue web_constructor(JSContext *ctx, JSValueConst new_target, int argc, JSValueConst *argv, int magic) {
    Interface *f = &ifaces[magic];
    if (JS_IsUndefined(new_target)) return JS_ThrowTypeError(ctx, "Failed to construct '%s': Please use the 'new' operator, this DOM object constructor cannot be called as a function.", f->name);
    if (f->constructor < 0) return JS_ThrowTypeError(ctx, "Illegal constructor");
    /* The constructor of a custom element is found by the class that was called. */
    JSValue r = f->flags & F_NEW_TARGET ? invoke(ctx, f->constructor, 0, 1, &new_target) : invoke(ctx, f->constructor, 0, argc, argv);
    if (JS_IsException(r) || !JS_IsObject(r)) return r;
    JSValue proto = JS_GetProperty(ctx, new_target, JS_ATOM_prototype);
    if (JS_IsObject(proto)) JS_SetPrototype(ctx, r, proto);
    JS_FreeValue(ctx, proto);
    return r;
}

/* ---- Objects that answer for obj[0] and obj.name. ---- */

/* While this is set, the named and indexed properties step aside. */
static int plain;

static JSValue ask(JSContext *ctx, int32_t member, uint32_t id, int argc, JSValueConst *argv) { return invoke(ctx, member, id, argc, argv); }

static int exotic_get_own(JSContext *ctx, JSPropertyDescriptor *desc, JSValueConst obj, JSAtom prop) {
    Wrap *w = wrap_of(ctx, obj);
    if (!w || plain) return 0;
    Interface *f = &ifaces[w->iface];
    JSValue key, r;
    int flags = JS_PROP_ENUMERABLE | JS_PROP_CONFIGURABLE;
    if (__JS_AtomIsTaggedInt(prop) && f->index_get >= 0) {
        key = JS_NewInt32(ctx, __JS_AtomToUInt32(prop));
        r = ask(ctx, f->index_get, w->id, 1, &key);
        if (f->index_set >= 0) flags |= JS_PROP_WRITABLE;
    } else {
        if (f->name_get < 0 || is_symbol(ctx, prop)) return 0;
        if (!(f->flags & F_OVERRIDES)) {
            /* What the prototypes have comes first. */
            JSObject *p = JS_VALUE_GET_OBJ(obj)->shape->proto;
            if (p) { int has = JS_HasProperty(ctx, JS_MKPTR(JS_TAG_OBJECT, p), prop); if (has) return has < 0 ? -1 : 0; }
        }
        key = JS_AtomToString(ctx, prop);
        r = ask(ctx, f->name_get, w->id, 1, &key);
        JS_FreeValue(ctx, key);
        if (f->name_set >= 0) flags |= JS_PROP_WRITABLE;
        if (f->flags & F_HIDDEN_NAMES) flags &= ~JS_PROP_ENUMERABLE;
    }
    if (JS_IsException(r)) return -1;
    if (JS_IsUndefined(r)) return 0;
    if (desc) { desc->flags = flags; desc->value = r; desc->getter = JS_UNDEFINED; desc->setter = JS_UNDEFINED; } else JS_FreeValue(ctx, r);
    return 1;
}

static int exotic_names(JSContext *ctx, JSPropertyEnum **tab, uint32_t *count, JSValueConst obj) {
    Wrap *w = wrap_of(ctx, obj);
    *tab = NULL;
    *count = 0;
    if (!w) return 0;
    Interface *f = &ifaces[w->iface];
    uint32_t n = 0, names = 0;
    JSValue list = JS_UNDEFINED;
    if (f->index_get >= 0 && f->length >= 0) {
        JSValue l = ask(ctx, f->length, w->id, 0, NULL);
        if (JS_IsException(l)) return -1;
        JS_ToUint32(ctx, &n, l);
    }
    if (f->name_list >= 0) {
        list = ask(ctx, f->name_list, w->id, 0, NULL);
        if (JS_IsException(list)) return -1;
        JSValue l = JS_GetProperty(ctx, list, JS_ATOM_length);
        JS_ToUint32(ctx, &names, l);
    }
    if (n + names == 0) { JS_FreeValue(ctx, list); return 0; }
    JSPropertyEnum *out = js_malloc(ctx, sizeof(*out) * (n + names));
    if (!out) { JS_FreeValue(ctx, list); return -1; }
    for (uint32_t i = 0; i < n; i++) { out[i].atom = JS_NewAtomUInt32(ctx, i); out[i].is_enumerable = 1; }
    for (uint32_t i = 0; i < names; i++) {
        JSValue s = JS_GetPropertyUint32(ctx, list, i);
        out[n + i].atom = JS_ValueToAtom(ctx, s);
        out[n + i].is_enumerable = 1;
        JS_FreeValue(ctx, s);
    }
    JS_FreeValue(ctx, list);
    *tab = out;
    *count = n + names;
    return 0;
}

static int exotic_delete(JSContext *ctx, JSValueConst obj, JSAtom prop) {
    Wrap *w = wrap_of(ctx, obj);
    if (!w) return 1;
    Interface *f = &ifaces[w->iface];
    int has = exotic_get_own(ctx, NULL, obj, prop);
    if (has <= 0) return has < 0 ? -1 : 1;
    if (f->name_delete < 0 || (__JS_AtomIsTaggedInt(prop) && f->index_get >= 0)) return 0;
    JSValue key = JS_AtomToString(ctx, prop), r = ask(ctx, f->name_delete, w->id, 1, &key);
    JS_FreeValue(ctx, key);
    if (JS_IsException(r)) return -1;
    JS_FreeValue(ctx, r);
    return 1;
}

static int exotic_define(JSContext *ctx, JSValueConst obj, JSAtom prop, JSValueConst val, JSValueConst getter, JSValueConst setter, int flags) {
    Wrap *w = wrap_of(ctx, obj);
    if (w && !plain && !is_symbol(ctx, prop)) {
        Interface *f = &ifaces[w->iface];
        int32_t member = -1;
        int index = __JS_AtomIsTaggedInt(prop) && f->index_get >= 0;
        if (index) { member = f->index_set; if (member < 0) return JS_ThrowTypeErrorOrFalse(ctx, flags, "Index property setter is not supported."); }
        else if (f->name_set >= 0) {
            JSObject *p = JS_VALUE_GET_OBJ(obj)->shape->proto;
            if ((f->flags & F_OVERRIDES) || !p || JS_HasProperty(ctx, JS_MKPTR(JS_TAG_OBJECT, p), prop) <= 0) member = f->name_set;
        } else if (f->name_get >= 0) { int has = exotic_get_own(ctx, NULL, obj, prop); if (has) return has < 0 ? -1 : JS_ThrowTypeErrorOrFalse(ctx, flags, "Named property setter is not supported."); }
        if (member >= 0) {
            if (flags & (JS_PROP_HAS_GET | JS_PROP_HAS_SET)) return JS_ThrowTypeErrorOrFalse(ctx, flags, "Accessors are not supported.");
            JSValue args[2] = { JS_AtomToValue(ctx, prop), js_dup(val) };
            JSValue r = ask(ctx, member, w->id, 2, vc(args));
            JS_FreeValue(ctx, args[0]);
            JS_FreeValue(ctx, args[1]);
            if (JS_IsException(r)) return -1;
            JS_FreeValue(ctx, r);
            return 1;
        }
    }
    return JS_DefineProperty(ctx, obj, prop, val, getter, setter, flags | JS_PROP_NO_EXOTIC);
}

static JSClassExoticMethods exotic_methods = { .get_own_property = exotic_get_own, .get_own_property_names = exotic_names, .delete_property = exotic_delete, .define_own_property = exotic_define };

/* document.all */
static JSValue wrap_call(JSContext *ctx, JSValueConst func, JSValueConst this_val, int argc, JSValueConst *argv, int flags) {
    Wrap *w = wrap_of(ctx, func);
    if (!w || argc < 1 || !(ifaces[w->iface].flags & F_CALLABLE)) return JS_NULL;
    JSAtom a = JS_ValueToAtom(ctx, argv[0]);
    JSValue v = JS_GetProperty(ctx, func, a);
    JS_FreeAtom(ctx, a);
    if (JS_IsUndefined(v)) return JS_NULL;
    return v;
}

/* ---- The table of interfaces. ---- */

static uint32_t rd(const uint8_t **p, int bytes) { uint32_t v = 0; for (int i = 0; i < bytes; i++) v |= (uint32_t)(*p)[i] << (8 * i); *p += bytes; return v; }
static char *rd_text(const uint8_t **p) { uint32_t n = rd(p, 1); char *s = malloc(n + 1); memcpy(s, *p, n); s[n] = 0; *p += n; return s; }

KW_EXPORT(kw_table) int32_t kw_table(const uint8_t *p) {
    ifaces_n = rd(&p, 2);
    members_n = rd(&p, 2);
    ifaces = calloc(ifaces_n, sizeof(Interface));
    members = calloc(members_n, sizeof(Member));
    if (!ifaces || !members) return -1;
    uint32_t at = 0;
    for (uint32_t i = 0; i < ifaces_n; i++) {
        Interface *f = &ifaces[i];
        f->name = rd_text(&p);
        f->parent = (int16_t)rd(&p, 2);
        f->flags = rd(&p, 2);
        int16_t special[8];
        for (int k = 0; k < 8; k++) special[k] = (int16_t)rd(&p, 2);
        f->constructor = special[0]; f->length = special[1]; f->index_get = special[2]; f->index_set = special[3];
        f->name_get = special[4]; f->name_set = special[5]; f->name_delete = special[6]; f->name_list = special[7];
        f->first = at;
        f->count = rd(&p, 2);
        for (int32_t k = 0; k < f->count; k++, at++) {
            Member *m = &members[at];
            m->kind = rd(&p, 1);
            m->name = rd_text(&p);
            m->flags = rd(&p, 1);
            m->required = rd(&p, 1);
            m->iface = i;
            m->setter = (int16_t)rd(&p, 2);
            m->types_len = rd(&p, 1);
            uint8_t *types = malloc(m->types_len + 1);
            memcpy(types, p, m->types_len);
            p += m->types_len;
            m->types = types;
            if (m->kind == M_CONSTANT) { memcpy(&m->constant, p, 8); p += 8; }
            if (m->kind == M_ALIAS) m->constant_or_alias = rd_text(&p);
            if (m->flags & MF_UNFORGEABLE && !(f->flags & F_GLOBAL)) f->flags |= F_OWN_MEMBERS;
        }
        if (f->parent >= 0) f->flags |= ifaces[f->parent].flags & F_OWN_MEMBERS;
    }
    return 0;
}

static JSAtom member_atom(JSContext *ctx, Member *m) {
    if (!(m->flags & MF_SYMBOL)) return JS_NewAtom(ctx, m->name);
    if (!strcmp(m->name, "iterator")) return JS_DupAtom(ctx, JS_ATOM_Symbol_iterator);
    if (!strcmp(m->name, "asyncIterator")) return JS_DupAtom(ctx, JS_ATOM_Symbol_asyncIterator);
    return JS_DupAtom(ctx, JS_ATOM_Symbol_toPrimitive);
}

static void define_members(JSContext *ctx, JSValueConst target, JSValueConst constructor, Interface *f, int unforgeable) {
    for (int32_t i = f->first; i < f->first + f->count; i++) {
        Member *m = &members[i];
        if (m->flags & MF_HIDDEN || m->kind == M_SETTER || !!(m->flags & MF_UNFORGEABLE) != unforgeable) continue;
        int is_static = m->kind == M_STATIC_METHOD || m->kind == M_STATIC_ATTRIBUTE;
        if (is_static && JS_IsUndefined(constructor)) continue;
        JSValueConst on = is_static ? constructor : target;
        JSAtom atom = member_atom(ctx, m);
        int configurable = unforgeable ? 0 : JS_PROP_CONFIGURABLE;
        switch (m->kind) {
        case M_CONSTANT: {
            JSValue v = JS_NewFloat64(ctx, m->constant);
            if (m->constant == (int32_t)m->constant) v = JS_NewInt32(ctx, (int32_t)m->constant);
            JS_DefinePropertyValue(ctx, on, atom, js_dup(v), JS_PROP_ENUMERABLE);
            if (!JS_IsUndefined(constructor)) JS_DefinePropertyValue(ctx, constructor, atom, v, JS_PROP_ENUMERABLE);
            break;
        }
        case M_METHOD: case M_STATIC_METHOD: case M_STRINGIFIER: {
            JSCFunctionType ft; ft.generic_magic = is_static ? web_static : web_method;
            JSValue fn = JS_NewCFunction2(ctx, ft.generic, m->flags & MF_SYMBOL ? "[Symbol.iterator]" : m->name, m->required, JS_CFUNC_generic_magic, i);
            JS_DefinePropertyValue(ctx, on, atom, fn, (m->flags & MF_SYMBOL ? 0 : JS_PROP_ENUMERABLE) | configurable | (unforgeable ? 0 : JS_PROP_WRITABLE));
            break;
        }
        case M_ATTRIBUTE: case M_STATIC_ATTRIBUTE: case M_HANDLER: {
            char name[96];
            JSCFunctionType ft;
            JSValue g, s = JS_UNDEFINED;
            ft.getter_magic = m->kind == M_HANDLER ? web_handler_get : is_static ? web_static_getter : web_getter;
            snprintf(name, sizeof name, "get %s", m->name);
            g = JS_NewCFunction2(ctx, ft.generic, name, 0, JS_CFUNC_getter_magic, i);
            if (m->setter >= 0 || m->kind == M_HANDLER || m->flags & MF_REPLACEABLE) {
                ft.setter_magic = m->flags & MF_REPLACEABLE ? web_replace : m->kind == M_HANDLER ? web_handler_set : is_static ? web_static_setter : web_setter;
                snprintf(name, sizeof name, "set %s", m->name);
                s = JS_NewCFunction2(ctx, ft.generic, name, 1, JS_CFUNC_setter_magic, m->setter >= 0 ? m->setter : i);
            }
            JS_DefinePropertyGetSet(ctx, on, atom, g, s, JS_PROP_ENUMERABLE | configurable);
            break;
        }
        case M_ALIAS: {
            /* The name of another member, or of a function of Array.prototype after a '@'. */
            JSValueConst from = m->constant_or_alias[0] == '@' ? ctx->class_proto[JS_CLASS_ARRAY] : on;
            JSValue v = JS_GetPropertyStr(ctx, from, m->constant_or_alias + (m->constant_or_alias[0] == '@'));
            JS_DefinePropertyValue(ctx, on, atom, v, (m->flags & MF_SYMBOL ? 0 : JS_PROP_ENUMERABLE) | JS_PROP_CONFIGURABLE | JS_PROP_WRITABLE);
            break;
        }
        }
        JS_FreeAtom(ctx, atom);
    }
}

static void own_members(JSContext *ctx, JSValueConst v, int32_t iface) {
    int before = plain;
    plain = 1;
    for (int32_t i = iface; i >= 0; i = ifaces[i].parent) define_members(ctx, v, JS_UNDEFINED, &ifaces[i], 1);
    plain = before;
}

static JSValue iface_constructor(JSContext *ctx, int32_t i);

/* Makes the prototype and the constructor of an interface when something needs them for the first time. */
static JSValue iface_proto(JSContext *ctx, int32_t i) {
    Realm *r = realm_of(ctx);
    if (!JS_IsUndefined(r->protos[i])) return js_dup(r->protos[i]);
    Interface *f = &ifaces[i];
    JSValue up = f->parent >= 0 ? iface_proto(ctx, f->parent) : js_dup(ctx->class_proto[JS_CLASS_OBJECT]);
    JSValue proto = JS_NewObjectProto(ctx, up);
    JS_FreeValue(ctx, up);
    if (JS_IsException(proto)) return proto;
    r->protos[i] = js_dup(proto);
    JSValue c = JS_UNDEFINED;
    if (!(f->flags & (F_NO_OBJECT | F_NAMESPACE))) {
        JSCFunctionType ft; ft.constructor_magic = web_constructor;
        JSValue base = f->parent >= 0 ? iface_constructor(ctx, f->parent) : js_dup(ctx->function_proto);
        c = JS_NewCFunction3(ctx, ft.generic, f->name, f->constructor >= 0 ? members[f->constructor].required : 0, JS_CFUNC_constructor_or_func_magic, i, JS_IsUndefined(base) ? ctx->function_proto : base, 0);
        JS_FreeValue(ctx, base);
        JS_DefinePropertyValue(ctx, c, JS_ATOM_prototype, js_dup(proto), 0);
        JS_DefinePropertyValue(ctx, proto, JS_ATOM_constructor, js_dup(c), JS_PROP_WRITABLE | JS_PROP_CONFIGURABLE);
        r->constructors[i] = c;
    }
    JS_DefinePropertyValue(ctx, proto, JS_ATOM_Symbol_toStringTag, JS_NewString(ctx, f->name), JS_PROP_CONFIGURABLE);
    if (!(f->flags & F_GLOBAL)) define_members(ctx, proto, c, f, 0);
    return proto;
}

static JSValue iface_constructor(JSContext *ctx, int32_t i) {
    JSValue p = iface_proto(ctx, i);
    JS_FreeValue(ctx, p);
    return js_dup(realm_of(ctx)->constructors[i]);
}

/* A property of the window that becomes the interface at its first use. */
static JSValue lazy_get(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv, int magic, JSValueConst *data) {
    /* These functions run in the realm of the caller, so they carry the number of their own. */
    ctx = realms[JS_VALUE_GET_INT(data[0])].ctx;
    if (!ctx) return JS_UNDEFINED;
    JSValue v = iface_constructor(ctx, magic);
    if (ifaces[magic].flags & F_NAMESPACE) { JS_FreeValue(ctx, v); v = iface_proto(ctx, magic); }
    JS_DefinePropertyValueStr(ctx, ctx->global_obj, ifaces[magic].name, js_dup(v), JS_PROP_WRITABLE | JS_PROP_CONFIGURABLE);
    return v;
}
static JSValue lazy_set(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv, int magic, JSValueConst *data) {
    ctx = realms[JS_VALUE_GET_INT(data[0])].ctx;
    if (!ctx) return JS_UNDEFINED;
    JS_DefinePropertyValueStr(ctx, ctx->global_obj, ifaces[magic].name, js_dup(argv[0]), JS_PROP_C_W_E);
    return JS_UNDEFINED;
}

/* ---- Small tools for the prelude, the part of the web interfaces that is written in JavaScript. ---- */

/* The private object of a wrapper. Listeners live there. */
static JSValue tool_extra(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    Wrap *w = wrap_of(ctx, argv[0]);
    JSValue *at = w ? &w->extra : NULL;
    if (!w && JS_IsObject(argv[0]))
        for (uint32_t i = 0; i < realms_n; i++) if (realms[i].ctx && JS_VALUE_GET_PTR(realms[i].ctx->global_obj) == JS_VALUE_GET_PTR(argv[0])) at = &realms[i].extra;
    if (!at) return JS_UNDEFINED;
    if (JS_IsUndefined(*at) && argc > 1 && JS_ToBool(ctx, argv[1])) *at = JS_NewObjectProto(ctx, JS_NULL);
    return js_dup(*at);
}
static JSValue tool_id(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    uint32_t id; int32_t iface;
    return host_of(ctx, argv[0], &id, &iface) ? JS_NewUint32(ctx, id) : JS_NewInt32(ctx, 0);
}
static JSValue tool_is(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    uint32_t id; int32_t iface;
    if (!host_of(ctx, argv[0], &id, &iface)) return JS_FALSE;
    const char *name = JS_ToCString(ctx, argv[1]);
    int r = 0;
    for (; iface >= 0 && name && !r; iface = ifaces[iface].parent) r = !strcmp(ifaces[iface].name, name);
    JS_FreeCString(ctx, name);
    return JS_NewBool(ctx, r);
}
static JSValue tool_undetectable(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    JS_SetIsHTMLDDA(ctx, argv[0]);
    return JS_UNDEFINED;
}
static JSValue tool_detach(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) { JS_DetachArrayBuffer(ctx, argv[0]); return JS_UNDEFINED; }
static JSValue tool_thrower(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    Realm *r = realm_of(ctx);
    JS_FreeValue(ctx, r->thrower);
    r->thrower = js_dup(argv[0]);
    JS_FreeValue(ctx, r->handler);
    r->handler = js_dup(argv[1]);
    return JS_UNDEFINED;
}
static JSValue tool_guard(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    Realm *r = realm_of(ctx);
    JS_FreeValue(ctx, r->guard);
    r->guard = js_dup(argv[0]);
    return JS_UNDEFINED;
}
/* eval() and the constructors of functions ask here. */
static int may_compile(JSContext *ctx, const JSCompileInfo *info, void *o) {
    Realm *r = realm_of(ctx);
    if (JS_IsUndefined(r->guard)) return 0;
    JSValue f = js_dup(r->guard), v = JS_Call(ctx, f, JS_UNDEFINED, 1, &info->code_string);
    JS_FreeValue(ctx, f);
    if (JS_IsException(v)) return -1;
    JS_FreeValue(ctx, v);
    return 0;
}
/* The global object of the realm in which a function was made. */
static JSValue tool_realm(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    JSContext *c = JS_IsObject(argv[0]) ? JS_GetFunctionRealm(ctx, argv[0]) : NULL;
    return c ? js_dup(c->global_obj) : JS_UNDEFINED;
}

static const JSCFunctionListEntry tools[] = {
    JS_CFUNC_DEF("extra", 2, tool_extra), JS_CFUNC_DEF("id", 1, tool_id), JS_CFUNC_DEF("is", 2, tool_is), JS_CFUNC_DEF("undetectable", 1, tool_undetectable),
    JS_CFUNC_DEF("detach", 1, tool_detach), JS_CFUNC_DEF("hooks", 2, tool_thrower), JS_CFUNC_DEF("realm", 1, tool_realm), JS_CFUNC_DEF("guard", 1, tool_guard),
};

/* ---- The life of the engine. ---- */

static int64_t clock_real(void *o) { return (int64_t)(host_now(0) * 1e6); }
static int64_t clock_steady(void *o) { return (int64_t)(host_now(1) * 1e6); }
static int time_offset(void *o, int64_t time) { return host_offset((double)time); }
static int random_bytes(void *o, uint8_t *buf, size_t n) { host_random((int32_t)buf, (int32_t)n); return 0; }
static int interrupted(JSContext *ctx, void *o) { return host_call(H_INTERRUPT, 0, 0, 0, 0); }

static void rejection(JSContext *ctx, JSValueConst promise, JSValueConst reason, bool handled, void *o) {
    int32_t p = handle_new(js_dup(promise), 1), e = handle_new(js_dup(reason), 1);
    host_call(H_REJECTION, handled, p, e, (int32_t)(realm_of(ctx) - realms));
}

static void dynamic_import(JSContext *ctx, const char *base, const char *name, JSValue token, JSValueConst attributes, void *o) {
    Slot s[3];
    s[0] = (Slot){ .tag = T_LATIN1, .p = (uint32_t)base, .n = strlen(base) };
    s[1] = (Slot){ .tag = T_LATIN1, .p = (uint32_t)name, .n = strlen(name) };
    s[2].tag = T_HANDLE;
    s[2].i = handle_new(JS_IsUndefined(attributes) ? JS_NewObject(ctx) : js_dup(attributes), 1);
    host_call(H_IMPORT, handle_new(token, 1), (int32_t)s, 0, (int32_t)(realm_of(ctx) - realms));
}

/* The full address of an import. Kotlin knows import maps. */
static char *module_normalize(JSContext *ctx, const char *base, const char *name, void *o) {
    Slot s[2];
    s[0] = (Slot){ .tag = T_LATIN1, .p = (uint32_t)base, .n = strlen(base) };
    s[1] = (Slot){ .tag = T_LATIN1, .p = (uint32_t)name, .n = strlen(name) };
    int32_t status = host_call(H_RESOLVE, (int32_t)s, 0, 0, (int32_t)(realm_of(ctx) - realms));
    if (status) { throw_slots(ctx, s, 1); return NULL; }
    JSValue v = get(ctx, &s[0]);
    const char *c = JS_ToCString(ctx, v);
    char *r = c ? js_strdup(ctx, c) : NULL;
    JS_FreeCString(ctx, c);
    JS_FreeValue(ctx, v);
    return r;
}

static JSModuleDef *module_load(JSContext *ctx, const char *name, void *o, JSValueConst attributes) {
    JS_ThrowTypeError(ctx, "Failed to fetch dynamically imported module: %s", name);
    return NULL;
}

static JSClassDef wrap_def = { "HostObject", .finalizer = wrap_finalizer, .gc_mark = wrap_mark };
static JSClassDef exotic_def = { "HostObject", .finalizer = wrap_finalizer, .gc_mark = wrap_mark, .exotic = &exotic_methods };
static JSClassDef callable_def = { "HostObject", .finalizer = wrap_finalizer, .gc_mark = wrap_mark, .exotic = &exotic_methods, .call = wrap_call };
static JSClassDef tree_def = { "Tree", .finalizer = tree_finalizer, .gc_mark = tree_mark };

/* A realm lives as long as something can reach it. The keeper hangs in its global object and holds what the table knows of it. */
static void keeper_mark(JSRuntime *r, JSValueConst v, JS_MarkFunc *mark) {
    Realm *m = JS_VALUE_GET_OBJ(v)->u.opaque;
    if (!m || !m->protos) return;
    for (uint32_t i = 0; i < ifaces_n; i++) { JS_MarkValue(r, m->protos[i], mark); JS_MarkValue(r, m->constructors[i], mark); }
    JS_MarkValue(r, m->thrower, mark);
    JS_MarkValue(r, m->handler, mark);
    JS_MarkValue(r, m->extra, mark);
    JS_MarkValue(r, m->guard, mark);
}
static void keeper_finalizer(JSRuntime *r, JSValueConst v) {
    Realm *m = JS_VALUE_GET_OBJ(v)->u.opaque;
    if (!m || !m->protos) return;
    JSValue *protos = m->protos, *constructors = m->constructors, thrower = m->thrower, handler = m->handler, extra = m->extra, guard = m->guard;
    uint32_t window = m->window;
    memset(m, 0, sizeof *m);
    m->thrower = m->handler = m->extra = m->guard = JS_UNDEFINED;
    for (uint32_t i = 0; i < ifaces_n; i++) { JS_FreeValueRT(r, protos[i]); JS_FreeValueRT(r, constructors[i]); }
    JS_FreeValueRT(r, thrower);
    JS_FreeValueRT(r, handler);
    JS_FreeValueRT(r, extra);
    JS_FreeValueRT(r, guard);
    free(protos);
    free(constructors);
    if (!ending) host_call(H_FINALIZE, window, 0, 0, 0);
}
static JSClassDef keeper_def = { "Keeper", .finalizer = keeper_finalizer, .gc_mark = keeper_mark };

KW_EXPORT(kw_start) int32_t kw_start(uint32_t memory_limit, uint32_t stack_size) {
    JSRuntimeOptions options = { .version = 1, .random_bytes = random_bytes, .realtime_clock = clock_real, .monotonic_clock = clock_steady, .timezone_offset = time_offset };
    rt = JS_NewRuntime3(&options);
    if (!rt) return -1;
    JS_SetMemoryLimit(rt, memory_limit);
    JS_SetMaxStackSize(rt, stack_size);
    JS_UpdateStackTop(rt);
    JS_SetInterruptHandler(rt, interrupted, NULL);
    JS_SetHostPromiseRejectionTracker(rt, rejection, NULL);
    JS_SetDynamicCodeHooks(rt, &(JSDynamicCodeHooks){ .ensure_can_compile = may_compile }, NULL);
    JS_SetModuleLoaderFunc2(rt, module_normalize, module_load, NULL, NULL);
    JS_SetDynamicImportFunc(rt, dynamic_import, NULL);
    JS_NewClassID(rt, &wrap_class);
    JS_NewClassID(rt, &exotic_class);
    JS_NewClassID(rt, &callable_class);
    JS_NewClassID(rt, &tree_class);
    JS_NewClassID(rt, &keeper_class);
    if (JS_NewClass(rt, wrap_class, &wrap_def) || JS_NewClass(rt, exotic_class, &exotic_def) || JS_NewClass(rt, callable_class, &callable_def) || JS_NewClass(rt, tree_class, &tree_def) || JS_NewClass(rt, keeper_class, &keeper_def)) return -1;
    return 0;
}

/* A new global object for the window `window` of the interface `iface`. Its number comes back, or -1. */
KW_EXPORT(kw_realm) int32_t kw_realm(uint32_t window, int32_t iface) {
    uint32_t n = 0;
    while (n < realms_n && realms[n].ctx) n++;
    if (n == realms_n) {
        /* The contexts point at their entries, so the table never moves. */
        if (!realms) realms = calloc(256, sizeof(Realm));
        if (!realms || n >= 256) return -1;
        realms_n++;
    }
    Realm *r = &realms[n];
    memset(r, 0, sizeof *r);
    r->thrower = r->handler = r->extra = r->guard = JS_UNDEFINED;
    r->window = window;
    r->global_iface = iface;
    r->protos = malloc(ifaces_n * sizeof(JSValue));
    r->constructors = malloc(ifaces_n * sizeof(JSValue));
    if (!r->protos || !r->constructors) return -1;
    for (uint32_t i = 0; i < ifaces_n; i++) r->protos[i] = r->constructors[i] = JS_UNDEFINED;
    JSContext *ctx = JS_NewContext(rt);
    if (!ctx) return -1;
    JS_SetContextOpaque(ctx, r);
    r->ctx = ctx;
    r->is_open = 1;
    JSValue keeper = JS_NewObjectClass(ctx, keeper_class), hidden = js_new_symbol(ctx, "keeper", JS_ATOM_TYPE_PRIVATE);
    if (JS_IsException(keeper) || JS_IsException(hidden)) return -1;
    JS_VALUE_GET_OBJ(keeper)->u.opaque = r;
    JSAtom name = js_symbol_to_atom(ctx, hidden);
    if (JS_DefinePropertyValue(ctx, ctx->global_obj, name, keeper, 0) < 0) return -1;
    JS_FreeAtom(ctx, name);
    JSValueConst global = ctx->global_obj, number = JS_MKVAL(JS_TAG_INT, n);
    for (uint32_t i = 0; i < ifaces_n; i++) {
        if (ifaces[i].flags & F_NO_OBJECT) continue;
        JSAtom a = JS_NewAtom(ctx, ifaces[i].name);
        JS_DefinePropertyGetSet(ctx, global, a, JS_NewCFunctionData(ctx, lazy_get, 0, i, 1, &number), JS_NewCFunctionData(ctx, lazy_set, 1, i, 1, &number), JS_PROP_CONFIGURABLE);
        JS_FreeAtom(ctx, a);
    }
    if (iface >= 0) {
        JSValue proto = iface_proto(ctx, iface);
        JS_SetPrototype(ctx, global, proto);
        JS_FreeValue(ctx, proto);
        /* A window has its attributes as own properties, so that `var name` and the like find them. */
        for (int32_t i = iface; i >= 0; i = ifaces[i].parent) if (ifaces[i].flags & F_GLOBAL) { define_members(ctx, global, JS_UNDEFINED, &ifaces[i], 0); define_members(ctx, global, JS_UNDEFINED, &ifaces[i], 1); }
    }
    return n;
}

/* Kotlin needs the realm no more. It goes away with the last thing that reaches into it. */
KW_EXPORT(kw_realm_end) void kw_realm_end(int32_t n) {
    if (n < 0 || n >= (int32_t)realms_n || !realms[n].ctx || !realms[n].is_open) return;
    realms[n].is_open = 0;
    JS_FreeContext(realms[n].ctx);
}

static int32_t finish(JSContext *ctx, JSValue v, Slot *out) {
    if (JS_IsException(v)) {
        JSValue e = JS_GetException(ctx);
        out->tag = T_EXCEPTION;
        out->aux = JS_IsUncatchableError(e);
        out->i = handle_new(e, 1);
        return 1;
    }
    /* Kotlin owns what it gets back: a handle, or the slot 1 keeps a string alive until the next call. */
    static JSValue kept;
    static int has_kept;
    if (has_kept) { JS_FreeValueRT(rt, kept); has_kept = 0; }
    int e = put_any(ctx, out, &v, 1);
    kept = v;
    has_kept = 1;
    return e ? -1 : 0;
}

#define REALM(n) ((n) >= 0 && (n) < (int32_t)realms_n ? realms[n].ctx : NULL)

/* Runs a script. The texts are UTF-16 or ASCII, in io[0] and io[1]. Flags: 1 only when it is a function for an attribute, 2 compiles a module,
 * 4 compiles a script to bytes at io[0], which Kotlin frees, and 8 runs such bytes. Only Kotlin's own scripts come as bytes. */
KW_EXPORT(kw_eval) int32_t kw_eval(int32_t realm, int32_t flags, int32_t line) {
    JSContext *ctx = REALM(realm);
    if (!ctx) return -1;
    if (flags & 8) {
        JSValue f = JS_ReadObject(ctx, (const uint8_t *)io[0].p, io[0].n, JS_READ_OBJ_BYTECODE);
        free((void *)io[0].p);
        return finish(ctx, JS_IsException(f) ? f : JS_EvalFunction(ctx, f), &io[0]);
    }
    JSValue code = get_string(ctx, &io[0]), name = get_string(ctx, &io[1]);
    size_t n = 0;
    const char *c = JS_ToCStringLen(ctx, &n, code), *file = JS_ToCString(ctx, name);
    JSValue v = JS_EXCEPTION;
    if (c && file) {
        JSEvalOptions o = { .version = JS_EVAL_OPTIONS_VERSION, .eval_flags = flags & 2 ? JS_EVAL_TYPE_MODULE | JS_EVAL_FLAG_COMPILE_ONLY : flags & 4 ? JS_EVAL_TYPE_GLOBAL | JS_EVAL_FLAG_COMPILE_ONLY : JS_EVAL_TYPE_GLOBAL, .filename = file, .line_num = line };
        kw_defer_resolve = !!(flags & 2);
        v = JS_Eval2(ctx, c, n, &o);
        kw_defer_resolve = 0;
    }
    JS_FreeCString(ctx, c);
    JS_FreeCString(ctx, file);
    JS_FreeValue(ctx, code);
    JS_FreeValue(ctx, name);
    if (flags & 4 && !JS_IsException(v)) {
        size_t size = 0;
        uint8_t *bytes = JS_WriteObject(ctx, &size, v, JS_WRITE_OBJ_BYTECODE | JS_WRITE_OBJ_STRIP_SOURCE);
        JS_FreeValue(ctx, v);
        if (!bytes) return finish(ctx, JS_EXCEPTION, &io[0]);
        uint8_t *own = malloc(size);
        if (own) memcpy(own, bytes, size);
        js_free(ctx, bytes);
        if (!own) return finish(ctx, JS_ThrowOutOfMemory(ctx), &io[0]);
        io[0].tag = T_BYTES;
        io[0].p = (uint32_t)own;
        io[0].n = size;
        return 0;
    }
    if (flags & 2 && !JS_IsException(v)) {
        /* A module: its handle, and the names that it imports as a list. */
        JSModuleDef *m = JS_VALUE_GET_PTR(v);
        JSValue list = JS_NewArray(ctx);
        for (int i = 0; i < m->req_module_entries_count; i++) {
            JS_DefinePropertyValueUint32(ctx, list, i * 2, JS_AtomToString(ctx, m->req_module_entries[i].module_name), JS_PROP_C_W_E);
            JSValue t = JS_IsObject(m->req_module_entries[i].attributes) ? JS_GetPropertyStr(ctx, m->req_module_entries[i].attributes, "type") : JS_UNDEFINED;
            JS_DefinePropertyValueUint32(ctx, list, i * 2 + 1, t, JS_PROP_C_W_E);
        }
        io[1].tag = T_HANDLE;
        io[1].i = handle_new(list, 1);
        io[0].tag = T_HANDLE;
        io[0].i = handle_new(v, 1);
        return 0;
    }
    return finish(ctx, v, &io[0]);
}

/* Links and runs a module whose imports are all compiled. A promise comes back. */
KW_EXPORT(kw_module_run) int32_t kw_module_run(int32_t realm, int32_t handle) {
    JSContext *ctx = REALM(realm);
    if (!ctx) return -1;
    JSValueConst v = handle_get(handle);
    if (JS_VALUE_GET_TAG(v) != JS_TAG_MODULE) return -1;
    JSModuleDef *m = JS_VALUE_GET_PTR(v);
    if (js_resolve_module(ctx, m) < 0) return finish(ctx, JS_EXCEPTION, &io[0]);
    return finish(ctx, JS_EvalFunction(ctx, js_dup(v)), &io[0]);
}
KW_EXPORT(kw_module_namespace) int32_t kw_module_namespace(int32_t realm, int32_t handle) {
    JSContext *ctx = REALM(realm);
    JSValueConst v = handle_get(handle);
    if (!ctx || JS_VALUE_GET_TAG(v) != JS_TAG_MODULE) return -1;
    return finish(ctx, JS_GetModuleNamespace(ctx, JS_VALUE_GET_PTR(v)), &io[0]);
}
KW_EXPORT(kw_module_meta) int32_t kw_module_meta(int32_t realm, int32_t handle) {
    JSContext *ctx = REALM(realm);
    JSValueConst v = handle_get(handle);
    if (!ctx || JS_VALUE_GET_TAG(v) != JS_TAG_MODULE) return -1;
    return finish(ctx, JS_GetImportMeta(ctx, JS_VALUE_GET_PTR(v)), &io[0]);
}

/* Calls a function: io[0] is `this`, the arguments follow. */
KW_EXPORT(kw_call) int32_t kw_call(int32_t realm, int32_t handle, int32_t argc) {
    JSContext *ctx = REALM(realm);
    if (!ctx || argc < 0 || argc > MAX_ARGS) return -1;
    JSValue f = js_dup(handle_get(handle)), args[MAX_ARGS], self = get(ctx, &io[0]);
    for (int i = 0; i < argc; i++) args[i] = get(ctx, &io[i + 1]);
    JSContext *c = JS_IsObject(f) ? JS_GetFunctionRealm(ctx, f) : ctx;
    if (!c || !realm_of(c)->protos) c = ctx;
    JSValue r = JS_Call(c, f, self, argc, vc(args));
    for (int i = 0; i < argc; i++) JS_FreeValue(ctx, args[i]);
    JS_FreeValue(ctx, self);
    JS_FreeValue(ctx, f);
    return finish(c, r, &io[0]);
}

/* Reads a property. The name is in io[0], or the index is `index` when it is not negative. */
KW_EXPORT(kw_get) int32_t kw_get(int32_t realm, int32_t handle, int32_t index) {
    JSContext *ctx = REALM(realm);
    if (!ctx) return -1;
    JSValueConst o = handle_get(handle);
    if (index >= 0) return finish(ctx, JS_GetPropertyUint32(ctx, o, index), &io[0]);
    JSValue name = get_string(ctx, &io[0]);
    JSAtom a = JS_ValueToAtom(ctx, name);
    JSValue v = JS_GetProperty(ctx, o, a);
    JS_FreeAtom(ctx, a);
    JS_FreeValue(ctx, name);
    return finish(ctx, v, &io[0]);
}

/* Writes a property: the name is in io[0], the value in io[1]. The handle 0 is the global object. */
KW_EXPORT(kw_set) int32_t kw_set(int32_t realm, int32_t handle) {
    JSContext *ctx = REALM(realm);
    if (!ctx) return -1;
    JSValue name = get_string(ctx, &io[0]), v = get(ctx, &io[1]);
    JSAtom a = JS_ValueToAtom(ctx, name);
    int r = JS_SetProperty(ctx, handle ? handle_get(handle) : ctx->global_obj, a, v);
    JS_FreeAtom(ctx, a);
    JS_FreeValue(ctx, name);
    return r < 0 ? finish(ctx, JS_EXCEPTION, &io[0]) : 0;
}

/* A string of any value, as String() makes it. */
KW_EXPORT(kw_text) int32_t kw_text(int32_t realm, int32_t handle, int32_t json) {
    JSContext *ctx = REALM(realm);
    if (!ctx) return -1;
    JSValueConst v = handle_get(handle);
    return finish(ctx, json ? JS_JSONStringify(ctx, v, JS_UNDEFINED, JS_UNDEFINED) : JS_ToString(ctx, v), &io[0]);
}

/* A handle for a value that Kotlin wrote into io[0]. */
KW_EXPORT(kw_handle) int32_t kw_handle(int32_t realm) {
    JSContext *ctx = REALM(realm);
    return ctx ? handle_new(get(ctx, &io[0]), 1) : 0;
}

/* The tools of the prelude, as a handle. */
KW_EXPORT(kw_tools) int32_t kw_tools(int32_t realm) {
    JSContext *ctx = REALM(realm);
    if (!ctx) return 0;
    JSValue o = JS_NewObject(ctx);
    JS_SetPropertyFunctionList(ctx, o, tools, countof(tools));
    return handle_new(o, 1);
}

/* The prototype of an interface, as a handle. */
KW_EXPORT(kw_proto) int32_t kw_proto(int32_t realm, int32_t iface) {
    JSContext *ctx = REALM(realm);
    return ctx && iface >= 0 && iface < (int32_t)ifaces_n ? handle_new(iface_proto(ctx, iface), 1) : 0;
}

/* Runs up to `max` jobs of promises. It returns how many ran. A job that threw ends the run with -1 - ran, its error in io[0]. */
KW_EXPORT(kw_jobs) int32_t kw_jobs(int32_t max) {
    for (int32_t i = 0; i < max; i++) {
        JSContext *ctx;
        int r = JS_ExecutePendingJob(rt, &ctx);
        if (r == 0) return i;
        if (r < 0) { finish(ctx, JS_EXCEPTION, &io[0]); return -1 - i; }
    }
    return max;
}

/* Puts the object in io[0] between the prototype of an interface and the prototype above it. */
KW_EXPORT(kw_chain) void kw_chain(int32_t realm, int32_t iface) {
    JSContext *ctx = REALM(realm);
    if (!ctx || iface < 0 || iface >= (int32_t)ifaces_n) return;
    JSValue proto = iface_proto(ctx, iface), v = get(ctx, &io[0]);
    if (JS_IsObject(v)) JS_SetPrototype(ctx, proto, v);
    JS_FreeValue(ctx, v);
    JS_FreeValue(ctx, proto);
}

/* The handle of the global object. */
KW_EXPORT(kw_global) int32_t kw_global(int32_t realm) { JSContext *ctx = REALM(realm); return ctx ? handle_new(js_dup(ctx->global_obj), 1) : 0; }

KW_EXPORT(kw_gc) void kw_gc(void) { JS_RunGC(rt); }
KW_EXPORT(kw_used) uint32_t kw_used(void) { return rt->malloc_state.malloc_size; }
