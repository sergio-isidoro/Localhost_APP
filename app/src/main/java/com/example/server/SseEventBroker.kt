package com.example.server

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Lightweight thread-safe Server-Sent Events (SSE) broker keyed by normalized site folder URI.
 */
class SseEventBroker {

    data class SseEvent(
        val eventType: String,
        val dataJson: String
    ) {
        fun format(): String {
            val safeEvent = eventType.replace("\r", "").replace("\n", "").trim().ifBlank { "message" }
            val safeData = dataJson.replace("\r", "").split('\n').joinToString("\ndata: ")
            return "event: $safeEvent\ndata: $safeData\n\n"
        }
    }

    class Subscription internal constructor(
        private val folderKey: String,
        private val broker: SseEventBroker
    ) : AutoCloseable {
        internal val queue = LinkedBlockingQueue<SseEvent>(MAX_QUEUED_EVENTS)

        @Volatile
        private var closed = false

        fun poll(timeoutMs: Long): SseEvent? {
            if (closed) return null
            return runCatching { queue.poll(timeoutMs, TimeUnit.MILLISECONDS) }.getOrNull()
        }

        override fun close() {
            if (closed) return
            closed = true
            broker.unsubscribe(folderKey, this)
        }
    }

    private val subscribersByFolder = ConcurrentHashMap<String, CopyOnWriteArrayList<Subscription>>()

    fun subscribe(rawFolderKey: String): Subscription {
        val key = normalizeKey(rawFolderKey)
        val sub = Subscription(key, this)
        subscribersByFolder.getOrPut(key) { CopyOnWriteArrayList() }.add(sub)
        return sub
    }

    fun publish(rawFolderKey: String, eventType: String, dataJson: String) {
        val key = normalizeKey(rawFolderKey)
        val subs = subscribersByFolder[key] ?: return
        if (subs.isEmpty()) return
        val event = SseEvent(eventType, dataJson)
        for (sub in subs) {
            if (!sub.queue.offer(event)) {
                sub.queue.poll()
                sub.queue.offer(event)
            }
        }
    }

    fun subscriberCount(rawFolderKey: String): Int =
        subscribersByFolder[normalizeKey(rawFolderKey)]?.size ?: 0

    private fun unsubscribe(key: String, subscription: Subscription) {
        subscribersByFolder[key]?.let { list ->
            list.remove(subscription)
            if (list.isEmpty()) {
                subscribersByFolder.remove(key, list)
            }
        }
    }

    private fun normalizeKey(uri: String): String {
        val trimmed = uri.trim()
        return if (trimmed.startsWith("/")) trimmed.trimEnd('/') else trimmed
    }

    companion object {
        private const val MAX_QUEUED_EVENTS = 64
    }
}
