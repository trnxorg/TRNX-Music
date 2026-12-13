package io.github.audiz.core

import platform.Foundation.NSLock

actual class PortableConcurrentMap<K : Any, V : Any> actual constructor() {
    private val lock = NSLock()
    private val map = mutableMapOf<K, V>()

    private fun <R> locked(block: () -> R): R {
        lock.lock()
        return try {
            block()
        } finally {
            lock.unlock()
        }
    }

    actual operator fun get(key: K): V? = locked { map[key] }
    actual operator fun set(key: K, value: V) = locked { map[key] = value }
    actual fun containsKey(key: K): Boolean = locked { map.containsKey(key) }
    actual fun putIfAbsent(key: K, value: V): V? = locked {
        val previous = map[key]
        if (previous == null) map[key] = value
        previous
    }
    actual fun getOrPut(key: K, defaultValue: () -> V): V = locked {
        map[key] ?: defaultValue().also { map[key] = it }
    }
    actual fun remove(key: K): V? = locked { map.remove(key) }
    actual fun clear() = locked { map.clear() }
    actual val size: Int get() = locked { map.size }
    actual fun keysSnapshot(): Set<K> = locked { map.keys.toSet() }
    actual fun snapshot(): Map<K, V> = locked { map.toMap() }
}
