package dev.kasumi.camera

import android.util.Range
import android.util.Size as ScreenSize
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.kasumi.camera.camera.CaptureRatio
import dev.kasumi.camera.camera.CaptureMode
import dev.kasumi.camera.camera.Exposure
import dev.kasumi.camera.camera.ExposurePlan
import dev.kasumi.camera.camera.Metering
import dev.kasumi.camera.camera.ProSettings
import dev.kasumi.camera.ui.Grid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val SECOND = 1_000_000_000L
private const val LIGHT_PERIOD = SECOND / 100
private const val WIDTH = 1000f

/** Tests the metering and the composition guides, which don't need a camera. */
@RunWith(AndroidJUnit4::class)
class CaptureTest {

    private val plan = ExposurePlan(Range(50, 12800), Range(SECOND / 16000, SECOND * 30))

    @Test
    fun stepPrintingOnlyHoldsVideoFrames() {
        val state = CameraState(pro = ProSettings(hasStepPrint = true))
        assertEquals(ProSettings(), state.captureSettings)
        assertEquals(state.pro, state.copy(mode = CaptureMode.Video).captureSettings)
    }

    @Test
    fun limitsAlwaysWin() {
        val settings = listOf(
            ProSettings(isoMax = 320),
            ProSettings(isoMax = 1600, slowestNs = SECOND / 60),
            ProSettings(slowestNs = SECOND / 125),
            ProSettings(hasStepPrint = true),
        )
        val scenes = listOf(1e6, 1e8, 1e9, 1e10, 1e11, 1e13)
        for (setting in settings) {
            for (total in scenes) {
                val exposure = plan.split(total, setting, LIGHT_PERIOD)
                val slowest = minOf(setting.slowestNs ?: Long.MAX_VALUE, SECOND / setting.frameRate)
                assertTrue("$exposure is slower than the limit in $setting", exposure.shutterNs <= slowest)
                assertTrue("$exposure is above the ISO cap in $setting", exposure.iso <= (setting.isoMax ?: 12800))
            }
        }
    }

    @Test
    fun longExposuresMatchTheLightPulses() {
        val exposure = plan.split(1e10, ProSettings(hasStepPrint = true), LIGHT_PERIOD)
        assertEquals("24 fps leaves room for four pulses of a 50 Hz lamp", 4 * LIGHT_PERIOD, exposure.shutterNs)
    }

    @Test
    fun meteringMovesTowardsItsTarget() {
        val spot = ProSettings(metering = Metering.Spot)
        val current = Exposure(400, SECOND / 100)
        val brighter = plan.next(current, brightness = 0.04f, ev = 0f, spot, LIGHT_PERIOD)
        val darker = plan.next(current, brightness = 0.7f, ev = 0f, spot, LIGHT_PERIOD)
        assertTrue("A dark spot needs more light: $brighter", brighter!!.total > current.total)
        assertTrue("A bright spot needs less light: $darker", darker!!.total < current.total)
        assertNull("Nothing changes at the target", plan.next(current, 0.17f, ev = 0f, spot, LIGHT_PERIOD))
        assertNotNull("EV moves the target", plan.next(current, 0.17f, ev = -0.7f, spot, LIGHT_PERIOD))

        val highlight = ProSettings(metering = Metering.Highlight)
        assertNull("Highlights sit just below white", plan.next(current, 0.72f, ev = 0f, highlight, LIGHT_PERIOD))
    }

    @Test
    fun blurKeepsTheBrightnessAndIsShorterInBrightLight() {
        val indoors = Exposure(800, SECOND / 50)
        val blurred = plan.blurred(indoors.total, SECOND / 10)
        assertEquals(SECOND / 10, blurred.shutterNs)
        assertEquals(indoors.total, blurred.total, indoors.total * 0.01)

        val outdoors = Exposure(50, SECOND / 1000)
        assertEquals(outdoors, plan.blurred(outdoors.total, SECOND / 10))
    }

    @Test
    fun everyGridFitsEveryRatio() {
        for (ratio in CaptureRatio.entries) {
            val aspect = ratio.portrait(ScreenSize(1224, 2720)).toFloat()
            // The second size is the same frame on its side.
            for (size in listOf(Size(WIDTH, WIDTH / aspect), Size(WIDTH / aspect, WIDTH))) {
                for (grid in Grid.entries - Grid.Off) {
                    val bounds = Path().apply { grid.lines(this, size) }.getBounds()
                    assertTrue("$grid is empty at ${ratio.label}", bounds.width > 0f || bounds.height > 0f)
                    assertTrue(
                        "$grid leaves the ${ratio.label} frame: $bounds in $size",
                        bounds.left > -1f && bounds.top > -1f &&
                            bounds.right < size.width + 1f && bounds.bottom < size.height + 1f,
                    )
                }
            }
        }
    }

    @Test
    fun everyGridIsDifferent() {
        val shapes = Grid.entries.map { grid ->
            Path().apply { grid.lines(this, Size(750f, 1000f)) }.asAndroidPath().approximate(0.5f).toList()
        }
        assertEquals(Grid.entries.size, shapes.toSet().size)
    }
}
