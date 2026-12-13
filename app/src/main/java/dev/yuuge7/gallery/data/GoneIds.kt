package dev.yuuge7.gallery.data

/**
 * Decides which indexed photos are really gone from the device, so their labels and faces can be
 * removed. Getting this wrong deletes people's names, so every doubt keeps the index.
 */
object GoneIds {
    /**
     * Ids of [known] that are neither [live] nor still on the device. [present] is asked only about
     * the missing ones, after [live] was taken: it returns those MediaStore still has in any state
     * (trashed, pending, or restored since [live] was read); null means the query failed, and then
     * nothing counts as gone. Nothing counts as gone unless [fullyReadable] says storage is mounted
     * and access is full: otherwise an unmounted volume or access cut down to "selected photos" would
     * make every photo it hides look deleted.
     */
    suspend fun find(
        known: Collection<Long>,
        live: Set<Long>,
        present: suspend (missing: List<Long>) -> Set<Long>?,
        fullyReadable: () -> Boolean,
    ): List<Long> {
        val missing = known.filter { it !in live }
        if (missing.isEmpty()) return emptyList()
        if (!fullyReadable()) return emptyList()
        val stillThere = present(missing) ?: return emptyList()
        return missing.filter { it !in stillThere }
    }
}
