package io.github.audiz.core

import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** Единое время эпохи для кэшей и TTL на всех поддерживаемых платформах. */
@OptIn(ExperimentalTime::class)
fun currentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()

/**
 * Небольшой общий контракт вместо java.util.concurrent.ConcurrentHashMap.
 * Нужен общему коду, который одновременно работает на JVM, Android и Kotlin/Native.
 */
expect class PortableConcurrentMap<K : Any, V : Any>() {
    operator fun get(key: K): V?
    operator fun set(key: K, value: V)
    fun containsKey(key: K): Boolean
    fun putIfAbsent(key: K, value: V): V?
    fun getOrPut(key: K, defaultValue: () -> V): V
    fun remove(key: K): V?
    fun clear()
    val size: Int
    fun keysSnapshot(): Set<K>
    fun snapshot(): Map<K, V>
}

/** Потокобезопасный set с одноразовым remove, используемый для bypass-флагов. */
class PortableConcurrentSet<T : Any>() : Iterable<T> {
    private val values = PortableConcurrentMap<T, Unit>()

    fun add(value: T): Boolean = values.putIfAbsent(value, Unit) == null
    operator fun contains(value: T): Boolean = values.containsKey(value)
    fun remove(value: T): Boolean = values.remove(value) != null
    fun clear() = values.clear()
    fun addAll(items: Iterable<T>) = items.forEach(::add)
    fun snapshot(): Set<T> = values.keysSnapshot()
    override fun iterator(): Iterator<T> = snapshot().iterator()
}
