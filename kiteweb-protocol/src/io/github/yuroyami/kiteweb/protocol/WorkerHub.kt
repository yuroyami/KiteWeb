package io.github.yuroyami.kiteweb.protocol

import io.github.yuroyami.kiteweb.base.InternalKiteWebApi

/**
 * Knows which page half made which worker, and carries messages between them. A worker is a page half of its own. [make] starts one
 * and gives it the message that opens it, [send] tells a half something, and [end] stops one. All calls come from one thread.
 */
@InternalKiteWebApi
public class WorkerHub<H : Any>(private val most: Int = 32, private val make: (owner: H, open: ToPage.Open) -> H, private val send: (H, ToPage) -> Unit, private val end: (H) -> Unit) {
    private class Peer<H>(val half: H, val id: Int)
    private class Shared<H>(val half: H, var clients: Int = 0, var last: Int = 0)
    private val peers = HashMap<H, HashMap<Int, Peer<H>>>()
    private val shared = HashMap<String, Shared<H>>()

    /** All workers that run now. */
    public val workers: Set<H> get() = started
    private val started = LinkedHashSet<H>()

    /** Takes a message of [from]. Workers are shared among those with the same [place]. */
    public fun take(from: H, message: FromPage.Worker, place: String, referrer: String) {
        val links = peers.getOrPut(from) { HashMap() }
        when (message.kind) {
            "start" -> {
                if (message.id <= 0 || message.id in links) return
                val (type, url, policy, name) = message.text.split('\n', limit = 4).also { if (it.size < 4) return }
                val key = if (type.startsWith("shared")) "$place\n$url\n$name" else null
                val known = key?.let { shared[it] }
                if (known == null && started.size >= most) { send(from, ToPage.Worker(message.id, "failed", "", null)); return }
                val half = known?.half ?: make(from, ToPage.Open(url, message.bytes?.decodeToString(), referrer, name, true, "{\"worker\":\"${type.filter { it in 'a'..'z' || it == ' ' }}\",\"policy\":\"${policy.filter { it >= ' ' }.replace("\\", "\\\\").replace("\"", "\\\"")}\"}")).also { started.add(it) }
                val own = if (key == null) 0 else { val s = known ?: Shared(half).also { shared[key] = it }; s.clients++; --s.last }
                links[message.id] = Peer(half, own)
                peers.getOrPut(half) { HashMap() }[own] = Peer(from, message.id)
            }
            "stop" -> links[message.id]?.let { leave(from, message.id) }
            "closed" -> if (from in started) remove(from)
            else -> links[message.id]?.let { send(it.half, ToPage.Worker(it.id, message.kind, message.text, message.bytes)) }
        }
    }

    private fun leave(half: H, id: Int) {
        val to = peers[half]?.remove(id) ?: return
        peers[to.half]?.remove(to.id)
        if (to.id == 0) { remove(to.half); return }
        val s = shared.values.firstOrNull { it.half == to.half } ?: return
        if (--s.clients == 0) remove(to.half)
    }
    /** Ends a worker with all that it has started. */
    private fun remove(half: H) {
        val open = arrayListOf(half)
        while (open.isNotEmpty()) {
            val h = open.removeAt(open.size - 1)
            if (!started.remove(h)) continue
            shared.entries.removeAll { it.value.half == h }
            for ((id, p) in peers.remove(h).orEmpty()) {
                peers[p.half]?.remove(p.id)
                if (id > 0) { if (p.id == 0) open.add(p.half) else shared.values.firstOrNull { it.half == p.half }?.let { if (--it.clients == 0) open.add(p.half) } }
            }
            end(h)
        }
    }

    /** The page half [half] is gone, and so are the workers that only it had. */
    public fun gone(half: H) { for (id in peers[half]?.keys?.toList().orEmpty()) leave(half, id); peers.remove(half) }
}
