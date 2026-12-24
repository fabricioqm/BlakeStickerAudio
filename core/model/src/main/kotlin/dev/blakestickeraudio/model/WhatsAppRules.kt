package dev.blakestickeraudio.model

/**
 * Limits WhatsApp applies to third-party stickers.
 *
 * Source: https://github.com/WhatsApp/stickers (Android README and StickerPackValidator), read on 2026-12-24.
 * Sticker sounds were added on 2026-12-10 and their size limit changed on 2026-12-14: check it again before editing.
 */
object WhatsAppRules {
    const val STICKER_SIZE = 512
    const val STATIC_MAX_BYTES = 100 * 1024
    const val ANIMATED_MAX_BYTES = 500 * 1024
    const val MIN_FRAME_MS = 8
    const val MAX_ANIMATION_MS = 10_000
    const val TRAY_SIZE = 96
    const val TRAY_MAX_BYTES = 50 * 1024
    const val MIN_PACK = 3
    const val MAX_PACK = 30
    const val MAX_EMOJIS = 3
    const val MAX_NAME = 128

    const val SOUND_MAX_BYTES = 256 * 1024
    const val SOUND_MAX_MS = 10_000
    const val SOUND_MIN_VERSION = "2.26.48.10"

    data class StickerFacts(
        val animated: Boolean,
        val width: Int,
        val height: Int,
        val sizeBytes: Long,
        val durationMs: Int = 0,
        val shortestFrameMs: Int = Int.MAX_VALUE,
        val soundBytes: Long? = null,
        val soundMs: Int? = null,
    )

    enum class Problem {
        WRONG_SIZE, TOO_HEAVY, TOO_LONG, FRAMES_TOO_SHORT, SOUND_TOO_HEAVY, SOUND_TOO_LONG, SOUND_EMPTY,
    }

    /** Everything WhatsApp would reject. A single invalid sticker makes it reject the whole pack. */
    fun check(sticker: StickerFacts): List<Problem> = buildList {
        if (sticker.width != STICKER_SIZE || sticker.height != STICKER_SIZE) add(Problem.WRONG_SIZE)
        if (sticker.sizeBytes > if (sticker.animated) ANIMATED_MAX_BYTES else STATIC_MAX_BYTES) add(Problem.TOO_HEAVY)
        if (sticker.animated) {
            if (sticker.durationMs > MAX_ANIMATION_MS) add(Problem.TOO_LONG)
            if (sticker.shortestFrameMs < MIN_FRAME_MS) add(Problem.FRAMES_TOO_SHORT)
        }
        sticker.soundBytes?.let { bytes ->
            if (bytes > SOUND_MAX_BYTES) add(Problem.SOUND_TOO_HEAVY)
            val ms = sticker.soundMs ?: 0
            if (ms > SOUND_MAX_MS) add(Problem.SOUND_TOO_LONG)
            if (bytes == 0L || ms <= 0) add(Problem.SOUND_EMPTY)
        }
    }

    /** A group of stickers that WhatsApp accepts as one pack. */
    data class PackPart<T>(val animated: Boolean, val number: Int, val stickers: List<T>) {
        val missing: Int get() = (MIN_PACK - stickers.size).coerceAtLeast(0)
        val isReady: Boolean get() = missing == 0

        /** Identifies the part inside its pack. Must not change while the pack exists. */
        val key: String get() = (if (animated) "a" else "s") + number
    }

    /**
     * Splits an app pack into WhatsApp packs: WhatsApp never mixes still and animated stickers, and accepts 30 per pack
     * at most. When the last group would have fewer than 3, it takes some from the previous one.
     */
    fun <T> split(stickers: List<T>, isAnimated: (T) -> Boolean): List<PackPart<T>> =
        listOf(false, true).flatMap { animated ->
            val group = stickers.filter { isAnimated(it) == animated }
            val chunks = group.chunked(MAX_PACK).map { it.toMutableList() }
            if (chunks.size > 1 && chunks.last().size < MIN_PACK) {
                val last = chunks.last()
                val previous = chunks[chunks.size - 2]
                while (last.size < MIN_PACK) last.add(0, previous.removeAt(previous.lastIndex))
            }
            chunks.mapIndexed { index, chunk -> PackPart(animated, index + 1, chunk) }
        }

    /** Compares dotted version names such as "2.26.48.10". */
    fun supportsSounds(versionName: String): Boolean {
        val installed = versionName.split('.').map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val required = SOUND_MIN_VERSION.split('.').map { it.toInt() }
        for (i in 0 until maxOf(installed.size, required.size)) {
            val a = installed.getOrElse(i) { 0 }
            val b = required.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return true
    }
}
