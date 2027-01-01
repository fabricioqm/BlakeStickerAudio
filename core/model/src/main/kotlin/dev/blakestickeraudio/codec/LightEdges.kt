package dev.blakestickeraudio.codec

/**
 * Makes the outline of a cut-out picture cheaper to store. WebP keeps the transparency exactly whatever the quality is, so
 * in a small frame the outline can take as much as everything else. Here it changes every two pixels and in fewer steps,
 * which at the size of a chat cannot be told apart and takes half the space.
 */
object LightEdges {
    private const val BLOCK = 2

    /** Transparency goes in steps of this size, which divides 255: what is solid stays solid. */
    private const val STEP = 17

    /** @param pixels [side] x [side] premultiplied pixels of four bytes, with the transparency in the highest one */
    fun apply(pixels: IntArray, side: Int) {
        require(side % BLOCK == 0 && pixels.size == side * side) { "Unexpected size" }
        for (top in 0 until side step BLOCK) for (left in 0 until side step BLOCK) {
            val at = top * side + left
            val a = pixels[at]
            val b = pixels[at + 1]
            val c = pixels[at + side]
            val d = pixels[at + side + 1]
            if (a ushr 24 == b ushr 24 && a ushr 24 == c ushr 24 && a ushr 24 == d ushr 24) continue
            fun sum(shift: Int) = (a ushr shift and 0xFF) + (b ushr shift and 0xFF) + (c ushr shift and 0xFF) + (d ushr shift and 0xFF)
            val alpha = sum(24)
            val stepped = (alpha + STEP * 2) / (STEP * 4) * STEP
            var mixed = stepped shl 24
            // Colors follow the transparency: they are stored multiplied by it.
            for (shift in 0..16 step 8) mixed = mixed or ((sum(shift) * stepped + alpha / 2) / alpha).coerceAtMost(stepped).shl(shift)
            pixels[at] = mixed
            pixels[at + 1] = mixed
            pixels[at + side] = mixed
            pixels[at + side + 1] = mixed
        }
    }
}
