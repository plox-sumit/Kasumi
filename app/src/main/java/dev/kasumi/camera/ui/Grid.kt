package dev.kasumi.camera.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp

private const val GOLDEN = 0.618034f
private const val SPIRAL_PIECES = 9
private const val SQUARES_ACROSS = 4

/** Mirrors a guide. */
enum class GridFlip(val x: Float, val y: Float) {
    None(1f, 1f),
    Across(-1f, 1f),
    Both(-1f, -1f),
    Down(1f, -1f),
}

/**
 * A composition guide. [lines] builds it for a frame of any size, so every guide works at every ratio.
 * Choosing a guide again moves on to its next flip in [flips].
 */
enum class Grid(
    val label: String,
    val flips: List<GridFlip> = listOf(GridFlip.None),
    val lines: Path.(Size) -> Unit,
) {
    Off("Off", lines = {}),
    Thirds("Thirds", lines = { cells(it, 1 / 3f, 2 / 3f) }),
    Golden("Golden ratio", lines = { cells(it, 1 - GOLDEN, GOLDEN) }),
    Spiral("Golden spiral", GridFlip.entries, lines = { goldenSpiral(it) }),
    Triangle("Golden triangle", listOf(GridFlip.None, GridFlip.Across), lines = { goldenTriangle(it) }),
    Diagonal("Diagonal", lines = { diagonals(it.toRect()) }),
    Method("45° method", lines = { cornerLines(it, it.minDimension, it.minDimension) }),
    Armature("Armature", lines = { armature(it) }),
    Symmetry("Symmetry", lines = { dynamicSymmetry(it) }),
    Cross("Cross", lines = { cells(it, 0.5f) }),
    Center("Center", lines = { centerMark(it) }),
    Squares("Squares", lines = { squares(it) }),
    Quarters("4A-4", lines = { cells(it, 0.25f, 0.5f, 0.75f) }),
    Sixths("6×6", lines = { cells(it, 1 / 6f, 1 / 3f, 0.5f, 2 / 3f, 5 / 6f) }),
    Rabatment("Rabatment", lines = { rabatment(it) }),
    Pyramid("Pyramid", listOf(GridFlip.None, GridFlip.Down), lines = { pyramid(it) }),
    Radial("Radial", lines = { radial(it) }),
    SafeArea("Safe area", lines = { safeArea(it) }),
}

/** Draws [grid]. The path is only built again when the size changes. */
fun Modifier.gridLines(grid: Grid, flip: GridFlip, color: Color, strokeWidth: Dp) = drawWithCache {
    val path = Path().apply { grid.lines(this, size) }
    val stroke = Stroke(strokeWidth.toPx())
    onDrawBehind { scale(flip.x, flip.y) { drawPath(path, color, style = stroke) } }
}

private fun Path.line(startX: Float, startY: Float, endX: Float, endY: Float) {
    moveTo(startX, startY)
    lineTo(endX, endY)
}

/** Lines down and across the frame at each of [stops], from 0 to 1. */
private fun Path.cells(size: Size, vararg stops: Float) = stops.forEach { stop ->
    line(size.width * stop, 0f, size.width * stop, size.height)
    line(0f, size.height * stop, size.width, size.height * stop)
}

private fun Path.diagonals(area: Rect) {
    line(area.left, area.top, area.right, area.bottom)
    line(area.right, area.top, area.left, area.bottom)
}

/** The same line from all four corners. It goes [x] inwards and [y] up or down. */
private fun Path.cornerLines(size: Size, x: Float, y: Float) {
    line(0f, 0f, x, y)
    line(size.width, 0f, size.width - x, y)
    line(0f, size.height, x, size.height - y)
    line(size.width, size.height, size.width - x, size.height - y)
}

/**
 * Cuts the frame in the golden ratio again and again, and joins the pieces with quarter turns. If the
 * frame isn't a golden rectangle, the spiral stretches to fill it.
 */
private fun Path.goldenSpiral(size: Size) {
    val firstSide = if (size.height >= size.width) 0 else 1
    var rest = size.toRect()
    repeat(SPIRAL_PIECES) { step ->
        val side = (step + firstSide) % 4
        val cutX = rest.width * GOLDEN
        val cutY = rest.height * GOLDEN
        val (piece, pivot) = when (side) {
            0 -> rest.copy(top = rest.bottom - cutY).let { it to it.topRight }
            1 -> rest.copy(right = rest.left + cutX).let { it to it.bottomRight }
            2 -> rest.copy(bottom = rest.top + cutY).let { it to it.bottomLeft }
            else -> rest.copy(left = rest.right - cutX).let { it to it.topLeft }
        }
        addRect(piece)
        val oval = Rect(
            left = pivot.x - piece.width,
            top = pivot.y - piece.height,
            right = pivot.x + piece.width,
            bottom = pivot.y + piece.height,
        )
        arcTo(oval, startAngleDegrees = 90f * (side + 1), sweepAngleDegrees = 90f, forceMoveTo = true)
        rest = when (side) {
            0 -> rest.copy(bottom = piece.top)
            1 -> rest.copy(left = piece.right)
            2 -> rest.copy(top = piece.bottom)
            else -> rest.copy(right = piece.left)
        }
    }
}

/** A diagonal, and lines from the other two corners that meet it at right angles. */
private fun Path.goldenTriangle(size: Size) {
    val (width, height) = size
    val meet = height * height / (width * width + height * height)
    line(0f, height, width, 0f)
    line(0f, 0f, width * meet, height * (1 - meet))
    line(width, height, width * (1 - meet), height * meet)
}

/** The 14 lines of the harmonic armature. */
private fun Path.armature(size: Size) {
    val (width, height) = size
    diagonals(size.toRect())
    cornerLines(size, width / 2, height)
    cornerLines(size, width, height / 2)
    moveTo(width / 2, 0f)
    lineTo(width, height / 2)
    lineTo(width / 2, height)
    lineTo(0f, height / 2)
    close()
}

/** The diagonals, and a line from each corner that crosses the opposite diagonal at a right angle. */
private fun Path.dynamicSymmetry(size: Size) {
    val (width, height) = size
    diagonals(size.toRect())
    if (height >= width) {
        cornerLines(size, width, width * width / height)
    } else {
        cornerLines(size, height * height / width, height)
    }
}

private fun Path.centerMark(size: Size) {
    val middle = size.center
    val reach = size.minDimension * 0.12f
    addOval(Rect(middle, reach * 0.6f))
    line(middle.x - reach, middle.y, middle.x + reach, middle.y)
    line(middle.x, middle.y - reach, middle.x, middle.y + reach)
}

/** Square cells at every ratio, measured from the middle. */
private fun Path.squares(size: Size) {
    val cell = size.minDimension / SQUARES_ACROSS
    val middle = size.center
    var offset = 0f
    while (offset < size.maxDimension / 2) {
        for (distance in setOf(offset, -offset)) {
            val x = middle.x + distance
            val y = middle.y + distance
            if (x > 0f && x < size.width) line(x, 0f, x, size.height)
            if (y > 0f && y < size.height) line(0f, y, size.width, y)
        }
        offset += cell
    }
}

/** The square on each short side of the frame, with its diagonals. */
private fun Path.rabatment(size: Size) {
    val side = size.minDimension
    val squares = listOf(
        Rect(0f, 0f, side, side),
        Rect(size.width - side, size.height - side, size.width, size.height),
    )
    squares.forEach {
        addRect(it)
        diagonals(it)
    }
}

private fun Path.pyramid(size: Size) {
    moveTo(0f, size.height)
    lineTo(size.width / 2, 0f)
    lineTo(size.width, size.height)
}

private fun Path.radial(size: Size) {
    cells(size, 0.5f)
    diagonals(size.toRect())
    addOval(Rect(size.center, size.minDimension / 6))
    addOval(Rect(size.center, size.minDimension / 3))
}

/** The action-safe and title-safe areas for video: 90% and 80% of the frame. */
private fun Path.safeArea(size: Size) {
    addRect(Rect(size.width * 0.05f, size.height * 0.05f, size.width * 0.95f, size.height * 0.95f))
    addRect(Rect(size.width * 0.1f, size.height * 0.1f, size.width * 0.9f, size.height * 0.9f))
}
