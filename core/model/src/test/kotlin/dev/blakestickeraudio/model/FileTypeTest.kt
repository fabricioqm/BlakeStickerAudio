package dev.blakestickeraudio.model

import org.junit.Test
import kotlin.test.assertEquals

class FileTypeTest {
    private fun type(start: String) = FileType.of(start.toByteArray(Charsets.ISO_8859_1).copyOf(64))

    @Test fun `files are what their first bytes say`() {
        val expected = mapOf(
            "\u00ff\u00d8\u00ff\u00e1" to FileType.JPEG, "\u0089PNG\r\n\u001a\n" to FileType.PNG, "GIF89a" to FileType.GIF, "RIFF\u0001\u0002\u0003\u0004WEBPVP8 " to FileType.WEBP,
            "BM\u0010\u0020\u0000\u0000\u0000\u0000\u0000\u0000" to FileType.BMP, "II*\u0000" to FileType.RAW, "\u0000\u0000\u0000\u0018ftypheic" to FileType.HEIF, "\u0000\u0000\u0000\u0018ftypavif" to FileType.HEIF,
            // Videos and sounds: Android says what they are.
            "\u0000\u0000\u0000\u0018ftypmp42" to FileType.OTHER, "RIFF\u0001\u0002\u0003\u0004WAVEfmt " to FileType.OTHER, "OggS" to FileType.OTHER, "ID3" to FileType.OTHER, "\u001aE\u00df\u00a3" to FileType.OTHER,
            "\u0000\u0000\u0000\u0018ftypisom" to FileType.OTHER, "BMabcdefgh" to FileType.OTHER,
        )
        for ((start, type) in expected) assertEquals(type, type(start), start)
    }

    @Test fun `programs and documents are recognized`() {
        for (start in listOf("PK\u0003\u0004", "\u007fELF", "MZ\u0090", "dex\n035", "%PDF-1.7", "#!/bin/sh", "Rar!", "<!DOCTYPE html>", "  <HTML>", "\u00ef\u00bb\u00bf<?xml", "<svg xmlns")) {
            assertEquals(FileType.FOREIGN, type(start), start)
        }
        assertEquals(FileType.OTHER, FileType.of(ByteArray(0)))
    }
}
