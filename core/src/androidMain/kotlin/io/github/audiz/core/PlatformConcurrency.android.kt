package io.github.audiz.core

import java.util.concurrent.ConcurrentHashMap

actual class PortableConcurrentMap<K : Any, V : Any> actual constructor() {
    private val map = ConcurrentHashMap<K, V>()

    actual operator fun get(key: K): V? = map[key]
    actual operator fun set(key: K, value: V) { map[key] = value }
    actual fun containsKey(key: K): Boolean = map.containsKey(key)
    actual fun putIfAbsent(key: K, value: V): V? = map.putIfAbsent(key, value)
    actual fun getOrPut(key: K, defaultValue: () -> V): V = map.computeIfAbsent(key) { defaultValue() }
    actual fun remove(key: K): V? = map.remove(key)
    actual fun clear() = map.clear()
    actual val size: Int get() = map.size
    actual fun keysSnapshot(): Set<K> = map.keys.toSet()
    actual fun snapshot(): Map<K, V> = HashMap(map)
}
