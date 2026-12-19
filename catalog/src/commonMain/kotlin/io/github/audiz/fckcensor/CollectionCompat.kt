package io.github.audiz.fckcensor

/** Совместимость с JDK putIfAbsent для обычных mutableMapOf/LinkedHashMap на Native. */
internal fun <K, V> MutableMap<K, V>.putIfAbsent(key: K, value: V): V? {
    val previous = this[key]
    if (previous == null) this[key] = value
    return previous
}
