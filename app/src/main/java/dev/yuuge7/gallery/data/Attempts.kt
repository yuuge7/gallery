package dev.yuuge7.gallery.data

/**
 * Failed attempts per file version, kept for the life of the process. A background indexer marks a
 * photo it can't read as done so it isn't tried on every pass, but one failure may be passing (a
 * permission change mid-read, a busy thumbnail service, low memory): only after [max] failures of
 * the same version is it given up on. An edit (new dateModified) starts the count again.
 */
class Attempts(private val max: Int = 3) {
    private val counts = HashMap<Pair<Long, Long>, Int>()

    /** Records a failure of [id] at [version]. True once it has failed [max] times: stop trying. */
    @Synchronized
    fun failed(id: Long, version: Long): Boolean {
        val key = id to version
        val n = (counts[key] ?: 0) + 1
        if (n >= max) {
            counts.remove(key)
            return true
        }
        counts[key] = n
        return false
    }
}
