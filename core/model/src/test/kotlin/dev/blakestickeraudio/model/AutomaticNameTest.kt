package dev.blakestickeraudio.model

import java.time.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutomaticNameTest {
    @Test fun recognizesItsOwnNamesInEveryMonth() {
        for (month in 1..12) for (day in listOf(1, 28)) {
            val name = AutomaticName.at(LocalDateTime.of(2026, month, day, 9, 5))
            assertTrue(AutomaticName.matches(name), name)
        }
    }

    @Test fun namesWrittenByTheUserAreNotAutomatic() {
        for (name in listOf("Mis gatos", "Sticker", "Sticker 1", "Sticker de Ana, 10:30", "Sticker 24 dic, 21:05 (copia)")) assertFalse(AutomaticName.matches(name), name)
    }
}
