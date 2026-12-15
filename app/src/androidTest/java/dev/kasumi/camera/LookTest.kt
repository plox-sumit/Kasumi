package dev.kasumi.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.net.Uri
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.kasumi.camera.gl.PhotoProcessor
import dev.kasumi.camera.look.AsciiLook
import dev.kasumi.camera.look.CubeLut
import dev.kasumi.camera.look.EffectSetting
import dev.kasumi.camera.look.KASUMI_CATEGORY
import dev.kasumi.camera.look.Effects
import dev.kasumi.camera.look.Look
import dev.kasumi.camera.look.LookMode
import dev.kasumi.camera.look.LutStore
import dev.kasumi.camera.look.combinedAmounts
import dev.kasumi.camera.media.MediaLibrary
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

private const val TAG = "LookTest"
private const val WIDTH = 480
private const val HEIGHT = 640

/** Runs the real renderer on this device's GPU. New effects and LUTs are tested automatically. */
@RunWith(AndroidJUnit4::class)
class LookTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val processor = PhotoProcessor()

    @After
    fun tearDown() = processor.release()

    @Test
    fun noLookKeepsThePicture() {
        val difference = difference(scene(), render(Look()))
        Log.i(TAG, "no look: %.2f".format(Locale.ROOT, difference))
        assertTrue("The picture changed by $difference levels", difference < 1f)
    }

    @Test
    fun everyEffectChangesThePicture() {
        Effects.all.forEach { effect ->
            // The glow threshold only shows through an effect that glows.
            val base = if (effect.id == Effects.GLOW_THRESHOLD) mapOf("bloom" to 1f) else emptyMap()
            val original = render(Look(amounts = base))
            val amounts = if (effect.bipolar) listOf(-1f, effect.initial, 1f) else listOf(effect.initial, 1f)
            val differences = amounts.map { difference(original, render(Look(amounts = base + (effect.id to it)))) }
            Log.i(TAG, "${effect.id}: $amounts -> ${differences.map { "%.2f".format(Locale.ROOT, it) }}")
            assertTrue("${effect.id} changed nothing: $differences", differences.all { it > 0.5f })
        }
    }

    @Test
    fun monoIsGreyAndNegativeIsInverted() {
        val mono = render(Look(amounts = mapOf("mono" to 1f)))
        val negative = render(Look(amounts = mapOf("negative" to 1f)))
        val original = render(Look())
        for (y in 0 until HEIGHT step 16) {
            for (x in 0 until WIDTH step 16) {
                val grey = mono.getPixel(x, y)
                assertTrue(abs(Color.red(grey) - Color.blue(grey)) <= 2)
                val sum = Color.red(negative.getPixel(x, y)) + Color.red(original.getPixel(x, y))
                assertTrue("Red values add up to $sum, not 255", abs(sum - 255) <= 4)
            }
        }
    }

    @Test
    fun everyBundledLutMatchesItsCubeFile() = runBlocking {
        val store = LutStore(context)
        val bundled = store.list().filter { it.isBundled }
        assertTrue("No bundled LUTs", bundled.isNotEmpty())
        bundled.forEach { entry ->
            val lut = store.load(entry)
            assertEquals(33, lut.size)
            val originals = InstrumentationRegistry.getInstrumentation().context.assets
            val reference = originals.open(entry.id.removeSuffix(".lut") + ".cube").use { CubeLut.parse(it) }
            assertArrayEquals(entry.name, reference.data, lut.data, 0f)
            val difference = difference(lut.applyTo(scene()), render(Look(lut)))
            Log.i(TAG, "${entry.name}: GPU differs from the file by %.2f".format(Locale.ROOT, difference))
            assertTrue("${entry.name} differs by $difference levels", difference < 1.5f)
        }
    }

    @Test
    fun everyModeIsCompleteAndChangesThePicture() = runBlocking {
        val store = LutStore(context)
        val luts = store.list().filter { it.isBundled }
        val modes = LookMode.loadAll(context)
        assertEquals(
            listOf("Plastic Blue", "Chungking Step", "Cyber Glare", "Dead Flowers", "Fallen Angel B&W"),
            modes.map { it.name },
        )
        modes.forEach { mode ->
            val entry = luts.first { it.name == mode.lutName }
            assertEquals("${entry.name} thumbnail", 128, store.thumbnail(entry)?.width)
            val lut = store.load(entry)
            val difference = difference(render(Look()), render(Look(lut, mode.effects)))
            Log.i(TAG, "${mode.name}: changes the picture by %.2f".format(Locale.ROOT, difference))
            assertTrue("${mode.name} changed nothing", difference > 3f)
            assertTrue("${mode.name} needs its effects", difference(render(Look(lut)), render(Look(lut, mode.effects))) > 1f)
        }
    }

    @Test
    fun theLutArchiveIsListedWithCategoriesAndThumbnails() = runBlocking {
        val store = LutStore(context)
        val bundled = store.list().filter { it.isBundled }
        val archive = bundled.filter { it.category != KASUMI_CATEGORY }
        assertEquals(64, archive.size)
        assertEquals(13, archive.map { it.category }.distinct().size)
        bundled.forEach { assertEquals("${it.name} thumbnail", 128, store.thumbnail(it)?.width) }
        assertTrue("Listing must not read any LUT", bundled.none { store.loaded(it) != null })
    }

    @Test
    fun adjustmentsAddToEffectsAndStayInRange() {
        val effects = mapOf(
            "contrast" to EffectSetting(0.25f, enabled = true),
            "bloom" to EffectSetting(0.8f, enabled = true),
            "grain" to EffectSetting(0.5f, enabled = false),
        )
        val combined = combinedAmounts(effects, mapOf("contrast" to 0.5f, "bloom" to 0.5f, "grain" to 0.1f, "tint" to -0.2f))
        assertEquals(mapOf("contrast" to 0.75f, "bloom" to 1f, "grain" to 0.1f, "tint" to -0.2f), combined)
        assertTrue("Pro Adjust needs at least 10 adjustments", Effects.adjustable.size >= 10)
    }

    @Test
    fun noTwoBundledLutsAreTheSame() = runBlocking {
        val store = LutStore(context)
        val luts = store.list().filter { it.isBundled }.map { it.name to store.load(it) }
        assertEquals(luts.size, luts.map { it.first.lowercase(Locale.ROOT) }.distinct().size)
        for (i in luts.indices) for (j in i + 1 until luts.size) {
            val (nameA, a) = luts[i]
            val (nameB, b) = luts[j]
            // The same look: same grid, and no value more than 3 levels apart.
            val isSame = a.size == b.size && a.data.indices.all { abs(a.data[it] - b.data[it]) <= 3f / 255f }
            assertTrue("$nameA and $nameB are the same LUT", !isSame)
        }
    }

    @Test
    fun asciiDrawsCharactersOnBlackOrOverThePicture() {
        val plain = render(Look())
        val only = render(Look(ascii = AsciiLook(threshold = 0.2f)))
        val high = render(Look(ascii = AsciiLook(threshold = 0.7f)))
        val coloured = render(Look(ascii = AsciiLook(threshold = 0.2f, isColoured = true)))
        val live = render(Look(ascii = AsciiLook(threshold = 0.2f, hasBackground = true)))
        val black = { b: Bitmap -> countPixels(b) { Color.red(it) + Color.green(it) + Color.blue(it) < 15 } }
        val ink = { b: Bitmap -> countPixels(b) { Color.red(it) > 200 && Color.green(it) > 200 && Color.blue(it) > 200 } }
        val total = WIDTH * HEIGHT
        Log.i(TAG, "ascii: black ${black(only)}, ink ${ink(only)}, high-threshold ink ${ink(high)}, of $total")
        assertTrue("ASCII only is mostly black", black(only) > total / 2)
        assertTrue("It has white characters", ink(only) > total / 100)
        assertTrue("A higher threshold leaves more cells empty", ink(high) < ink(only))
        assertTrue("Coloured characters aren't all white", countPixels(coloured) { Color.red(it) > Color.blue(it) + 40 } > 0)
        assertTrue("The live background keeps the picture", black(live) < total / 20)
        assertTrue("and draws characters over it", difference(plain, live) > 2f)
    }

    private fun countPixels(bitmap: Bitmap, test: (Int) -> Boolean): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count(test)
    }

    @Test
    fun eachEffectHasOnePlaceAndItsOwnName() {
        assertTrue("An effect is in both places", Effects.panel.none { it in Effects.adjustable })
        assertEquals(Effects.all.size, Effects.panel.size + Effects.adjustable.size)
        assertEquals(Effects.all.size, Effects.all.map { it.label }.distinct().size)
    }

    @Test
    fun everyAdjustmentWorksOnTopOfAMode() = runBlocking {
        val store = LutStore(context)
        val mode = LookMode.loadAll(context).first()
        val lut = store.load(store.list().first { it.name == mode.lutName })
        // Grain is random, so it would make even two equal pictures different.
        val effects = (mode.effects - "grain").mapValues { EffectSetting(it.value, enabled = true) }
        val original = render(Look(lut, combinedAmounts(effects, emptyMap())))
        // The dither that hides banding is random too. It moves about a third of the values by one level.
        val noise = difference(original, render(Look(lut, combinedAmounts(effects, emptyMap()))))
        Log.i(TAG, "two equal pictures: %.2f".format(Locale.ROOT, noise))
        assertTrue("Two equal pictures differ by $noise levels", noise < 0.45f)
        Effects.adjustable.forEach { effect ->
            val adjusted = render(Look(lut, combinedAmounts(effects, mapOf(effect.id to 0.6f))))
            val difference = difference(original, adjusted)
            Log.i(TAG, "${effect.id} on ${mode.name}: %.2f".format(Locale.ROOT, difference))
            assertTrue("${effect.id} changed nothing: $difference, and noise is $noise", difference > noise * 1.5f)
        }
    }

    @Test
    fun effectsStackOnALut() = runBlocking {
        val store = LutStore(context)
        val lut = store.load(store.list().first { it.isBundled })
        val effects = mapOf("haze" to 0.6f, "halation" to 0.6f, "filmGrain" to 0.6f)
        val stacked = render(Look(lut, effects))
        assertTrue(difference(stacked, render(Look(lut))) > 1f)
        assertTrue(difference(stacked, render(Look(amounts = effects))) > 1f)
    }

    @Test
    fun selfieMirrorsTheUprightCropAtEveryRotation() = runBlocking {
        val crop = Rect(40, 40, 440, 600)
        for (rotation in listOf(0, 90, 180, 270)) {
            val back = processor.process(scene(), crop, rotation, Look())
            val front = processor.process(scene(), crop, rotation, Look(isSelfie = true))
            for (x in 0 until back.width step 19) for (y in 0 until back.height step 23) {
                val expected = Color.green(back.getPixel(back.width - 1 - x, y))
                assertTrue("Wrong mirror at $rotation", abs(Color.green(front.getPixel(x, y)) - expected) <= 2)
            }
        }
    }

    @Test
    fun textureAndDiffusionKeepDetailThroughSaveAndRecompression() = runBlocking {
        val library = MediaLibrary(context)
        val source = scene()
        // Compare adjacent stripes over a smooth background. Average across rows to cancel grain.
        fun contrast(image: Bitmap, mirrored: Boolean = false): Float {
            fun green(x: Int, y: Int) = Color.green(image.getPixel(if (mirrored) image.width - 1 - x else x, y))
            var total = 0f
            for (y in 204..275) for (x in 24..120 step 4) {
                total += green(x, y) - green(x + 2, y)
            }
            return total / (72 * 25)
        }
        val original = contrast(source)
        val exif = ExifInterface(ByteArrayOutputStream().apply {
            source.compress(Bitmap.CompressFormat.JPEG, 100, this)
        }.toByteArray().inputStream())
        for (grain in listOf("grain", "filmGrain", "coarseGrain")) {
            val look = Look(amounts = mapOf(grain to 0.4f, "softFocus" to 0.5f, "haze" to 0.5f, "bloom" to 0.5f))
            val rendered = render(look)
            val uri = library.savePhoto(rendered, exif)
            try {
                val saved = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it)!! }
                val jpeg = ByteArrayOutputStream().apply { saved.compress(Bitmap.CompressFormat.JPEG, 80, this) }
                val shared = BitmapFactory.decodeByteArray(jpeg.toByteArray(), 0, jpeg.size())
                val error = difference(rendered, saved)
                Log.i(TAG, "$grain JPEG error=$error, contrast $original -> ${contrast(saved)} -> ${contrast(shared)}")
                assertTrue("Too much JPEG error for $grain: $error", error < 2f)
                assertTrue("Detail lost after recompression for $grain", contrast(shared) > original * 0.6f)
                val selfie = render(look.copy(isSelfie = true))
                val selfieContrast = contrast(selfie, mirrored = true)
                Log.i(TAG, "$grain selfie contrast=$selfieContrast")
                assertTrue("Selfie lost detail with $grain", selfieContrast > original * 0.85f)
                assertTrue("Selfie filter missing", difference(selfie, render(Look(isSelfie = true))) > 2f)
            } finally {
                context.contentResolver.delete(uri, null, null)
            }
        }
    }

    @Test
    fun cropAndRotationGiveTheRequestedShape() = runBlocking {
        val source = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        Canvas(source).apply {
            drawColor(Color.BLUE)
            drawRect(0f, 0f, WIDTH / 2f, HEIGHT / 2f, Paint().apply { color = Color.RED })
        }
        val photo = processor.process(source, Rect(40, 40, 440, 600), rotation = 90, Look())
        assertEquals(560, photo.width)
        assertEquals(400, photo.height)
        assertTrue("A 90° turn moves the top-left corner to the top right", photo.getPixel(540, 20).isRed())
        assertTrue(!photo.getPixel(20, 20).isRed())
        assertTrue(!photo.getPixel(540, 380).isRed())
    }

    @Test
    fun importsCubeFilesAndRejectsOthers() = runBlocking {
        val store = LutStore(context)
        val good = cubeFile("My Look.cube", size = 33)
        val entry = store.import(Uri.fromFile(good))
        val imported = File(entry.id)
        val thumbnail = File(entry.id.removeSuffix(".cube") + ".png")
        try {
            assertTrue(store.list().first().id == entry.id)
            val lut: CubeLut = LutStore(context).load(entry)
            val rgb = floatArrayOf(0.2f, 0.5f, 0.8f)
            lut.sample(rgb)
            assertEquals("The test file swaps red and blue", 0.8f, rgb[0], 0.002f)
            assertEquals(0.2f, rgb[2], 0.002f)
            assertEquals("The thumbnail's lookup swaps them too", 0xFFCC8033.toInt(), lut.lookUp(0xFF3380CC.toInt()))
            assertTrue("Importing saves a thumbnail", thumbnail.exists())
            assertTrue(LutStore(context).thumbnail(entry)?.getPixel(64, 64) == lut.lookUp(scenePixel(64, 64)))
        } finally {
            imported.delete()
            thumbnail.delete()
        }

        val bad = File(context.cacheDir, "bad.cube").apply { writeText("LUT_3D_SIZE 33\n0 0 0\n") }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.import(Uri.fromFile(bad)) }
        }
        assertTrue(bad.delete() && good.delete())
    }

    /** A trilinear lookup on the CPU, to compare with the GPU. */
    private fun CubeLut.sample(rgb: FloatArray) {
        val low = IntArray(3)
        val fraction = FloatArray(3)
        for (axis in 0..2) {
            val span = domainMax[axis] - domainMin[axis]
            val position = ((rgb[axis] - domainMin[axis]) / span).coerceIn(0f, 1f) * (size - 1)
            low[axis] = position.toInt().coerceAtMost(size - 2)
            fraction[axis] = position - low[axis]
        }
        rgb.fill(0f)
        for (corner in 0..7) {
            var weight = 1f
            var index = 0
            var stride = 1
            for (axis in 0..2) {
                val step = corner shr axis and 1
                weight *= if (step == 1) fraction[axis] else 1f - fraction[axis]
                index += (low[axis] + step) * stride
                stride *= size
            }
            for (channel in 0..2) rgb[channel] += data[index * 3 + channel] * weight
        }
    }

    private fun CubeLut.applyTo(source: Bitmap): Bitmap {
        val pixels = IntArray(source.width * source.height)
        source.getPixels(pixels, 0, source.width, 0, 0, source.width, source.height)
        for (i in pixels.indices) {
            val rgb = floatArrayOf(Color.red(pixels[i]) / 255f, Color.green(pixels[i]) / 255f, Color.blue(pixels[i]) / 255f)
            sample(rgb)
            val (red, green, blue) = rgb.map { (it.coerceIn(0f, 1f) * 255f).roundToInt() }
            pixels[i] = Color.rgb(red, green, blue)
        }
        return Bitmap.createBitmap(pixels, source.width, source.height, Bitmap.Config.ARGB_8888)
    }

    private fun render(look: Look) = runBlocking {
        processor.process(scene(), Rect(0, 0, WIDTH, HEIGHT), rotation = 0, look)
    }

    /** Dark to light from left to right, with fine stripes, colour patches and one bright lamp. */
    private fun scene(): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        paint.shader = LinearGradient(0f, 0f, WIDTH.toFloat(), 0f, 0xFF101418.toInt(), 0xFFD8D0C8.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paint)
        paint.shader = null
        listOf(0xFFB04A3A, 0xFF4F8A4C, 0xFF3F62A8, 0xFFD9A07C).forEachIndexed { index, color ->
            paint.color = color.toInt()
            canvas.drawRect(index * 120f + 5, 290f, index * 120f + 115, 620f, paint)
        }
        paint.color = Color.GRAY
        for (x in 0 until WIDTH step 4) canvas.drawRect(x.toFloat(), 200f, x + 2f, 280f, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(120f, 150f, 40f, paint)
        return bitmap
    }

    /** A pixel of the scene that the bundled thumbnails show before any LUT. */
    private fun scenePixel(x: Int, y: Int): Int =
        context.assets.open("luts/thumbnail scene.png").use { BitmapFactory.decodeStream(it) }.getPixel(x, y)

    private fun cubeFile(name: String, size: Int) = File(context.cacheDir, name).apply {
        val last = size - 1f
        bufferedWriter().use { out ->
            out.write("# comment\nTITLE \"Swap\"\nLUT_3D_SIZE $size\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n")
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                out.write("${b / last} ${g / last} ${r / last}\n")
            }
        }
    }

    /** The average difference for each colour channel, in 8-bit levels. */
    private fun difference(a: Bitmap, b: Bitmap): Float {
        assertEquals(a.width, b.width)
        assertEquals(a.height, b.height)
        var total = 0L
        var count = 0
        for (y in 0 until a.height step 3) {
            for (x in 0 until a.width step 3) {
                val first = a.getPixel(x, y)
                val second = b.getPixel(x, y)
                total += abs(Color.red(first) - Color.red(second)) +
                    abs(Color.green(first) - Color.green(second)) +
                    abs(Color.blue(first) - Color.blue(second))
                count += 3
            }
        }
        return total / count.toFloat()
    }

    private fun Int.isRed() = Color.red(this) > 200 && Color.blue(this) < 60
}
