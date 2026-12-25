package sk.simondev.tabula.core.support

/** Bytes with value equality (Swift `Data`), for fields of data classes. Do not mutate [bytes]. */
class Data(val bytes: ByteArray) {
    val count: Int get() = bytes.size
    override fun equals(other: Any?): Boolean = other is Data && bytes.contentEquals(other.bytes)
    override fun hashCode(): Int = bytes.contentHashCode()
    override fun toString(): String = "$count bytes"
}
