package dev.blakestickeraudio.codec

/** Exact squared distance to the nearest zero of a line, in linear time (Felzenszwalb and Huttenlocher). */
internal class DistanceTransform(longest: Int) {
    val line = FloatArray(longest)
    val result = FloatArray(longest)
    private val sites = IntArray(longest)
    private val bounds = FloatArray(longest + 1)

    /** Transforms the first [n] values of [line], each 0, [FAR] or a distance from the other direction, into [result]. */
    fun run(n: Int) {
        var k = 0
        sites[0] = 0
        bounds[0] = -FAR
        bounds[1] = FAR
        for (q in 1 until n) {
            var s: Float
            while (true) {
                val p = sites[k]
                s = ((line[q] + q.toFloat() * q) - (line[p] + p.toFloat() * p)) / (2f * (q - p))
                if (s > bounds[k] || k == 0) break
                k--
            }
            if (s <= bounds[k]) {
                // Only possible for the first site: q replaces it.
                sites[0] = q
                bounds[1] = FAR
                continue
            }
            k++
            sites[k] = q
            bounds[k] = s
            bounds[k + 1] = FAR
        }
        k = 0
        for (q in 0 until n) {
            while (bounds[k + 1] < q) k++
            val d = (q - sites[k]).toFloat()
            result[q] = d * d + line[sites[k]]
        }
    }

    companion object {
        const val FAR = 1e9f
    }
}
