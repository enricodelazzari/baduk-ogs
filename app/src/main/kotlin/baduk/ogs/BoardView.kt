package baduk.ogs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import kotlin.math.floor

/** Room for the coordinates, on the left and below, in points of the board. */
private const val MARGIN = 0.8f

/** The board, with a faded stone on the [chosen] point; [onTap] receives the points touched. */
@Composable
fun BoardView(
    position: Position,
    chosen: Point?,
    isChosenBlack: Boolean,
    description: String,
    onTap: (Point) -> Unit,
    modifier: Modifier = Modifier,
) {
    val board = position.board
    val wood = wood
    val measurer = rememberTextMeasurer()
    val currentOnTap by rememberUpdatedState(onTap)
    Canvas(
        modifier
            .aspectRatio((board.width + MARGIN) / (board.height + MARGIN))
            .semantics { contentDescription = description }
            .pointerInput(board.width, board.height) {
                detectTapGestures {
                    val cell = size.width / (board.width + MARGIN)
                    val point = Point(floor(it.x / cell - MARGIN).toInt(), floor(it.y / cell).toInt())
                    if (point.x in 0 until board.width && point.y in 0 until board.height) currentOnTap(point)
                }
            },
    ) {
        val cell = size.width / (board.width + MARGIN)
        fun center(x: Int, y: Int) = Offset((x + MARGIN + 0.5f) * cell, (y + 0.5f) * cell)
        fun center(point: Point) = center(point.x, point.y)
        fun label(text: String, center: Offset) {
            val measured = measurer.measure(text, TextStyle(color = BlackStone, fontSize = (cell * 0.5f).toSp()))
            drawText(measured, topLeft = center - Offset(measured.size.width / 2f, measured.size.height / 2f))
        }

        drawRect(wood)
        val right = board.width - 1
        val bottom = board.height - 1
        for (x in 0..right) {
            drawLine(BoardLine, center(x, 0), center(x, bottom), cell * 0.04f)
            label(columnName(x), center(x, bottom) + Offset(0f, cell * 0.85f))
        }
        for (y in 0..bottom) {
            drawLine(BoardLine, center(0, y), center(right, y), cell * 0.04f)
            label("${board.height - y}", center(0, y) - Offset(cell * 0.85f, 0f))
        }
        for (star in starPoints(board)) drawCircle(BoardLine, cell * 0.1f, center(star))

        for (y in 0..bottom) for (x in 0..right) board[Point(x, y)]?.let { drawStone(it, center(x, y), cell) }
        position.lastMove?.let { move ->
            val isBlack = board[move] ?: return@let
            drawCircle(if (isBlack) WhiteStone else BlackStone, cell * 0.2f, center(move), style = Stroke(cell * 0.07f))
        }
        if (chosen != null) {
            // The lines of the board would be seen through it.
            drawCircle(wood, cell * 0.47f, center(chosen))
            drawStone(isChosenBlack, center(chosen), cell, 0.6f)
            drawCircle(Vermilion, cell * 0.14f, center(chosen))
        }
    }
}

private fun starPoints(board: Board): List<Point> {
    val size = board.width
    if (size != board.height || size !in listOf(9, 13, 19)) return emptyList()
    val near = if (size == 9) 2 else 3
    val lines = listOf(near, size / 2, size - 1 - near)
    val all = lines.flatMap { x -> lines.map { y -> Point(x, y) } }
    // The small boards only have those of the corners and of the middle.
    return if (size == 19) all else all.filter { (it.x == size / 2) == (it.y == size / 2) }
}

private fun DrawScope.drawStone(isBlack: Boolean, center: Offset, cell: Float, alpha: Float = 1f) {
    val color: Color = if (isBlack) BlackStone else WhiteStone
    drawCircle(color, cell * 0.47f, center, alpha)
    drawCircle(BlackStone, cell * 0.47f, center, alpha, Stroke(cell * 0.03f))
}
