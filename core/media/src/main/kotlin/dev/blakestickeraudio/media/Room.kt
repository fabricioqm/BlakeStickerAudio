package dev.blakestickeraudio.media

import java.io.File
import java.io.IOException

/** Room always left on the phone, whatever the app copies or prepares. */
private const val SPARE_BYTES = 100L * 1024 * 1024

/** How much can be written in this folder, which is created if needed: at most [limit], and without filling the phone. */
fun File.room(limit: Long = Long.MAX_VALUE): Long {
    mkdirs()
    val free = usableSpace - SPARE_BYTES
    if (free <= 0) throw IOException("No queda espacio en el teléfono")
    return minOf(limit, free)
}
