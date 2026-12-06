package ru.diary.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertFalse

class WallpaperTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun allFiveWallpapersChangeBetweenFrames() {
        for (mode in listOf("aurora", "bubbles", "stars", "waves", "gradient")) {
            val scene = ImageComposeScene(320, 420) {
                Box(Modifier.fillMaxSize().background(Color(0xff212121))) {
                    DiaryWallpaper(mode, intensity = .6f, accent = Color(0xffa6a6a6), dark = true)
                }
            }
            try {
                val first = scene.render(0).use { image -> image.encodeToData()!!.use { it.bytes } }
                for (frame in 1..16) scene.render(frame * 35_000_000L).close()
                val later = scene.render(17 * 35_000_000L).use { image -> image.encodeToData()!!.use { it.bytes } }
                assertFalse(first.contentEquals(later), "Обои $mode застыли между кадрами.")
            } finally {
                scene.close()
            }
        }
    }
}
