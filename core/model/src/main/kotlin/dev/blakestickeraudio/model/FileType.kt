package dev.blakestickeraudio.model

/** What a file is by its first bytes, which is what counts: its name and the type it declares can say anything. */
enum class FileType {
    JPEG, PNG, BMP,

    /** Photos without developing, such as DNG. */
    RAW,

    /** HEIC and AVIF. */
    HEIF,
    GIF, WEBP,

    /** Programs, documents and compressed files. */
    FOREIGN,

    /** Sound, video, or something that nobody knows how to open. */
    OTHER;

    companion object {
        /** How much of the file [of] needs. */
        const val HEAD = 64

        private val HEIF_BRANDS = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1", "avif", "avis")
        private val FOREIGN_STARTS = listOf(
            // APK, Office and any ZIP; Android, Linux and Windows programs; Java; PDF; old Office; 7z, RAR and gzip.
            "PK\u0003\u0004", "dex\n", "\u007fELF", "MZ", "\u00ca\u00fe\u00ba\u00be", "%PDF", "\u00d0\u00cf\u0011\u00e0", "7z\u00bc\u00af", "Rar!", "\u001f\u008b", "#!",
        )
        private val TEXT_STARTS = listOf("<!doctype", "<html", "<svg", "<?xml", "<script", "<?php")

        fun of(head: ByteArray): FileType {
            val text = String(head, 0, minOf(head.size, HEAD), Charsets.ISO_8859_1)
            fun at(position: Int, value: String) = text.startsWith(value, position)
            return when {
                at(0, "\u00ff\u00d8\u00ff") -> JPEG
                at(0, "\u0089PNG\r\n\u001a\n") -> PNG
                at(0, "GIF8") -> GIF
                at(0, "RIFF") && at(8, "WEBP") -> WEBP
                // Two letters are not enough: the four reserved bytes are always zero.
                at(0, "BM") && at(6, "\u0000\u0000\u0000\u0000") -> BMP
                at(0, "II*\u0000") || at(0, "MM\u0000*") -> RAW
                at(4, "ftyp") && text.drop(8).take(4) in HEIF_BRANDS -> HEIF
                FOREIGN_STARTS.any { at(0, it) } -> FOREIGN
                TEXT_STARTS.any { text.trimStart('\u00ef', '\u00bb', '\u00bf', ' ', '\r', '\n', '\t').startsWith(it, ignoreCase = true) } -> FOREIGN
                else -> OTHER
            }
        }
    }
}
