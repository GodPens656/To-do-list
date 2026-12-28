package ru.diary.compose

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopProfileTest {
    @Test
    fun installerChoiceIsUsedOnlyForPackagedAppWithoutOverride() {
        val chosen = File("Профиль пользователя").absoluteFile
        val source = File("checkout")
        val fallback = File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "Diary")
        assertEquals(chosen, desktopProfileRoot(null, null) { chosen.path })
        assertEquals(source, desktopProfileRoot(source, null) { error("Unexpected registry access") })
        assertEquals(File("custom"), desktopProfileRoot(source, "custom") { error("Unexpected registry access") })
        assertEquals(fallback, desktopProfileRoot(null, "") { null })
        assertEquals(fallback, desktopProfileRoot(null, null) { "relative" })
    }
}
