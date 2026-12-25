@file:Suppress("unused")

package android.util

import java.util.TreeMap

// Working stand-ins for the few Android collections Media3's TS parser needs. The android.jar of
// JVM unit tests has empty method bodies; test classes come first on the class path.

open class SparseArray<E> @JvmOverloads constructor(@Suppress("UNUSED_PARAMETER") capacity: Int = 10) {
    private val m = TreeMap<Int, E>()
    open fun get(k: Int): E? = m[k]
    open fun get(k: Int, d: E?): E? = m[k] ?: d
    fun contains(k: Int) = m.containsKey(k)
    fun put(k: Int, v: E) { m[k] = v }
    fun append(k: Int, v: E) { m[k] = v }
    fun remove(k: Int) { m.remove(k) }
    fun delete(k: Int) { m.remove(k) }
    fun removeAt(i: Int) { m.remove(keyAt(i)) }
    fun clear() = m.clear()
    fun size() = m.size
    fun keyAt(i: Int): Int = m.keys.elementAt(i)
    fun valueAt(i: Int): E = m.values.elementAt(i)
    fun indexOfKey(k: Int): Int = m.keys.indexOf(k)
}

class SparseIntArray @JvmOverloads constructor(@Suppress("UNUSED_PARAMETER") capacity: Int = 10) {
    private val m = TreeMap<Int, Int>()
    fun get(k: Int): Int = m[k] ?: 0
    fun get(k: Int, d: Int): Int = m[k] ?: d
    fun put(k: Int, v: Int) { m[k] = v }
    fun delete(k: Int) { m.remove(k) }
    fun clear() = m.clear()
    fun size() = m.size
    fun keyAt(i: Int): Int = m.keys.elementAt(i)
    fun valueAt(i: Int): Int = m.values.elementAt(i)
}

class SparseBooleanArray @JvmOverloads constructor(@Suppress("UNUSED_PARAMETER") capacity: Int = 10) {
    private val m = TreeMap<Int, Boolean>()
    fun get(k: Int): Boolean = m[k] ?: false
    fun get(k: Int, d: Boolean): Boolean = m[k] ?: d
    fun put(k: Int, v: Boolean) { m[k] = v }
    fun append(k: Int, v: Boolean) { m[k] = v }
    fun delete(k: Int) { m.remove(k) }
    fun clear() = m.clear()
    fun size() = m.size
    fun keyAt(i: Int): Int = m.keys.elementAt(i)
}
