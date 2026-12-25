package baduk.ogs

import org.json.JSONObject

data class Point(val x: Int, val y: Int) {
    /** As on the board of OGS: the letters skip the I. */
    fun name(height: Int): String = "${columnName(x)}${height - y}"
}

fun columnName(x: Int): String = "${"ABCDEFGHJKLMNOPQRSTUVWXYZ"[x]}"

/** The sides of the boards that the screen can draw. */
val BoardSizes = 1..25

/** The stones on a board, which is not always square. */
class Board(val width: Int, val height: Int) {
    private val stones = arrayOfNulls<Boolean>(width * height)

    /** Whether the stone is black, or null when there is none. */
    operator fun get(point: Point): Boolean? = stones[point.y * width + point.x]

    operator fun set(point: Point, isBlack: Boolean?) {
        stones[point.y * width + point.x] = isBlack
    }

    operator fun contains(point: Point) = point.x in 0 until width && point.y in 0 until height

    fun copy() = Board(width, height).also { stones.copyInto(it.stones) }

    override fun equals(other: Any?) = other is Board && width == other.width && stones.contentEquals(other.stones)

    override fun hashCode() = stones.contentHashCode()

    /** Returns how many stones of the opponent are captured. Does not check the rules: the site did. */
    fun play(point: Point, isBlack: Boolean): Int {
        this[point] = isBlack
        val captured = neighbors(point).sumOf { if (this[it] == !isBlack) removeWithoutLiberties(it) else 0 }
        removeWithoutLiberties(point)
        return captured
    }

    private fun neighbors(point: Point) = with(point) { listOf(Point(x - 1, y), Point(x + 1, y), Point(x, y - 1), Point(x, y + 1)) }
        .filter { it in this }

    private fun removeWithoutLiberties(start: Point): Int {
        val group = mutableSetOf(start)
        val toVisit = ArrayDeque(group)
        while (toVisit.isNotEmpty()) {
            for (near in neighbors(toVisit.removeFirst())) {
                if (this[near] == null) return 0
                if (this[near] == this[start] && group.add(near)) toVisit += near
            }
        }
        group.forEach { this[it] = null }
        return group.size
    }
}

/** What is on the board after a move; the captures are null when they are not known. */
class Position(val board: Board, val lastMove: Point?, val isPass: Boolean, val capturedByBlack: Int?, val capturedByWhite: Int?)

/** A game in progress, or just finished. The times are in milliseconds. */
class OpenGame(
    val id: Long,
    val black: Player,
    val white: Player,
    val width: Int,
    val height: Int,
    /** In the words of OGS: "play", "stone removal" or "finished". */
    val phase: String,
    /** The player who has to move. */
    private val currentPlayer: Long,
    /** When the time of [currentPlayer] ends, or null without a limit. */
    private val expiration: Long?,
    private val lastMoveAt: Long,
    private val pausedSince: Long?,
    private val blackTime: Long,
    private val whiteTime: Long,
    val komi: Double,
    val rules: String,
    val handicap: Int,
    /** A pass is null. */
    val moves: List<Point?>,
    /** Every position, from the empty board; or only the present one, when the moves alone do not explain it. */
    val positions: List<Position>,
    /** Only when it is finished. */
    val result: Game?,
) {
    val isPaused get() = pausedSince != null
    val isBlackToPlay get() = currentPlayer == black.id

    fun isTurnOf(playerId: Long) = phase == "play" && currentPlayer == playerId

    fun opponentOf(playerId: Long) = if (black.id == playerId) white else black

    val hasTimeLimit get() = expiration != null

    fun timeLeft(isBlack: Boolean, now: Long): Long? = when {
        expiration == null -> null
        isBlack != isBlackToPlay -> if (isBlack) blackTime else whiteTime
        // While paused the time stands still, except that who moves then receives the time of the next move.
        else -> (expiration - if (pausedSince != null) maxOf(pausedSince, lastMoveAt) else now).coerceAtLeast(0)
    }
}

/** Reads /games/ID/ for [playerId]; [state] is /games/ID/state/, needed only to show the board. */
fun parseOpenGame(json: JSONObject, playerId: Long, state: JSONObject? = null): OpenGame = parsing {
    val data = json.getJSONObject("gamedata")
    val clock = data.getJSONObject("clock")
    val control = data.optJSONObject("time_control") ?: JSONObject()
    val players = json.getJSONObject("players")
    fun player(color: String) = players.getJSONObject(color).let { Player(it.getLong("id"), it.text("username").ifEmpty { "?" }) }
    val width = data.getInt("width")
    val height = data.getInt("height")
    if (width !in BoardSizes || height !in BoardSizes) throw OgsException(Problem.BAD_ANSWER, "Board of $width×$height")
    val movesJson = data.getJSONArray("moves")
    val moves = (0 until movesJson.length()).map { index ->
        val move = movesJson.getJSONArray(index)
        Point(move.getInt(0), move.getInt(1)).takeIf { it.x in 0 until width && it.y in 0 until height }
    }
    val phase = data.text("phase")
    OpenGame(
        id = json.getLong("id"),
        black = player("black"),
        white = player("white"),
        width = width,
        height = height,
        phase = phase,
        currentPlayer = clock.optLong("current_player"),
        expiration = clock.optLong("expiration").takeIf { it > 0 && control.text("system") != "none" },
        lastMoveAt = clock.optLong("last_move"),
        pausedSince = listOf(data, clock).map { it.optLong("paused_since") }.firstOrNull { it > 0 },
        blackTime = timeOf(clock.opt("black_time"), control),
        whiteTime = timeOf(clock.opt("white_time"), control),
        komi = data.optDouble("komi", 0.0),
        rules = data.text("rules"),
        handicap = data.optInt("handicap"),
        moves = moves,
        positions = if (state == null) emptyList() else positions(data, moves, Board(width, height), state),
        result = if (phase == "finished") parseGame(json, playerId) else null,
    )
}

/** The time of who does not have to move. */
private fun timeOf(time: Any?, control: JSONObject): Long {
    val seconds = when (time) {
        is JSONObject -> time.optDouble("thinking_time", 0.0) + time.optDouble("block_time", 0.0) +
            time.optDouble("periods", 0.0) * time.optDouble("period_time", 0.0)
        // The same time for every move.
        else -> control.optDouble("per_move", 0.0)
    }
    return (seconds * 1000).toLong()
}

/** The site knows the board; the earlier positions are found by playing the moves, if that leads to the same board. */
private fun positions(data: JSONObject, moves: List<Point?>, board: Board, state: JSONObject): List<Position> {
    val rows = state.getJSONArray("board")
    val present = Board(board.width, board.height)
    for (y in 0 until board.height) for (x in 0 until board.width) {
        present[Point(x, y)] = when (rows.getJSONArray(y).getInt(x)) {
            1 -> true
            2 -> false
            else -> null
        }
    }
    val initial = data.optJSONObject("initial_state")
    for ((color, isBlack) in listOf("black" to true, "white" to false)) {
        initial?.text(color).orEmpty().chunked(2).filter { it.length == 2 }.map { Point(it[0] - 'a', it[1] - 'a') }
            .filter { it in board }.forEach { board[it] = isBlack }
    }
    var isBlack = data.text("initial_player") != "white"
    val freeStones = if (data.optBoolean("free_handicap_placement")) data.optInt("handicap") else 0
    var byBlack = 0
    var byWhite = 0
    val played = mutableListOf(Position(board.copy(), null, false, 0, 0))
    moves.forEachIndexed { index, move ->
        if (move != null) board.play(move, isBlack).let { if (isBlack) byBlack += it else byWhite += it }
        played += Position(board.copy(), move, move == null, byBlack, byWhite)
        // Black puts all the stones of the handicap before White plays.
        if (index + 1 >= freeStones) isBlack = !isBlack
    }
    if (board == present) return played
    val last = state.optJSONObject("last_move")?.let { Point(it.optInt("x", -1), it.optInt("y", -1)) }?.takeIf { it in board }
    return listOf(Position(present, last, false, null, null))
}

/** Two letters, column and row from the top left. */
fun moveJson(point: Point): String = JSONObject().put("move", "${'a' + point.x}${'a' + point.y}").toString()
