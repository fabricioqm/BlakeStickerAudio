package dev.blakestickeraudio.model

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Name of what the user has not named, such as "Sticker 24 dic, 21:05". Stickers with one take the name of their pack. */
object AutomaticName {
    private val format = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.forLanguageTag("es"))
    private val pattern = Regex("""Sticker \d{1,2} \p{L}+\.?, \d{2}:\d{2}""")

    fun at(moment: LocalDateTime): String = "Sticker " + moment.format(format)
    fun matches(name: String): Boolean = pattern.matches(name)
}
