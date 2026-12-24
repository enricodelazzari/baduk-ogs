package baduk.ogs

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import javax.crypto.spec.SecretKeySpec

const val HOUR = 3_600_000L

/** An invented online-go.com for who signed in: player 7, called Me. It accepts one access token at a time. */
class FakeAccountSite {

    class FakeGame(
        val id: Long,
        val opponent: String,
        val isBlack: Boolean = true,
        val size: Int = 9,
        val hoursLeft: Long = 50,
        val moves: MutableList<Point?> = mutableListOf(),
        var phase: String = "play",
        var isPaused: Boolean = false,
        val speed: String = "correspondence",
        val rengo: Boolean = false,
    ) {
        val isBlackToPlay get() = moves.size % 2 == 0
        val turn get() = if (isBlackToPlay == isBlack) 7 else 8

        fun row(): JSONObject {
            val me = JSONObject().put("id", 7).put("username", "Me")
            val rival = JSONObject().put("id", 8).put("username", opponent)
            return JSONObject().put("id", id).put("width", size).put("height", size).put("rengo", rengo)
                .put("players", JSONObject().put("black", if (isBlack) me else rival).put("white", if (isBlack) rival else me))
                .put("time_control_parameters", """{"speed": "$speed"}""")
                .put("ended", if (phase == "finished") "2026-03-05T12:20:12Z" else JSONObject.NULL)
                .put("outcome", if (phase == "finished") "Resignation" else "").put("white_lost", true).put("black_lost", false)
        }

        fun detail(): JSONObject {
            val now = System.currentTimeMillis()
            // Half a minute more, so that it does not change while the test runs.
            val clock = JSONObject().put("current_player", turn).put("last_move", now - HOUR).put("expiration", now + hoursLeft * HOUR + 30_000)
                .put("black_time", JSONObject().put("thinking_time", 72 * 3600)).put("white_time", JSONObject().put("thinking_time", 72 * 3600))
            val data = JSONObject().put("phase", phase).put("clock", clock).put("width", size).put("height", size)
                .put("time_control", JSONObject().put("system", "fischer")).put("komi", 6.5).put("rules", "japanese").put("handicap", 0)
                .put("moves", JSONArray(moves.map { JSONArray(listOf(it?.x ?: -1, it?.y ?: -1, 1000)) }))
                .put("initial_state", JSONObject().put("black", "").put("white", "")).put("initial_player", "black")
            if (isPaused) data.put("paused_since", now - 2 * HOUR)
            return row().put("gamedata", data)
        }

        fun state(): JSONObject {
            val board = Board(size, size)
            moves.forEachIndexed { index, move -> if (move != null) board.play(move, index % 2 == 0) }
            val rows = (0 until size).map { y -> JSONArray((0 until size).map { x -> board[Point(x, y)].let { if (it == null) 0 else if (it) 1 else 2 } }) }
            return JSONObject().put("board", JSONArray(rows)).put("move_number", moves.size)
        }
    }

    val requests = mutableListOf<Request>()
    val games = mutableListOf<FakeGame>()

    /** What to do instead of the usual answer, by the start of "METHOD path". */
    val surprises = mutableMapOf<String, () -> Unit>()
    var accessToken = "access-1"
    var refreshToken = "refresh-1"
    var life = 30 * 24 * 3600
    private var tokens = 1

    init {
        clientId = "client"
        send = ::answer
        secretKey = { SecretKeySpec(ByteArray(32) { 5 }, "AES") }
    }

    /** Signs in without showing the browser, and forgets the requests that this took. */
    fun signIn(context: Context) {
        val state = Account(context).startSignIn().getQueryParameter("state")
        check(Account(context).receive(Uri.parse("gobo://baduk-ogs/callback?code=good&state=$state")))
        Account(context).finishSignIn()
        requests.clear()
    }

    fun asked() = synchronized(requests) { requests.map { "${it.method} ${it.url.removePrefix(SITE)}" } }

    fun posts() = asked().filter { it.startsWith("POST /api") }

    fun error(code: Int, text: String = "") =
        OgsException(if (code == 429) Problem.TOO_MANY_REQUESTS else Problem.BAD_ANSWER, "HTTP $code $text".trim(), code)

    private fun answer(request: Request): ByteArray {
        synchronized(requests) { requests += request }
        check(request.url.startsWith("$SITE/")) { request.url }
        val path = request.url.removePrefix(SITE)
        val name = "${request.method} $path"
        surprises.entries.firstOrNull { name.startsWith(it.key) }?.value?.invoke()
        if (path == "/oauth2/token/") return newTokens(fields(request))
        if (path == "/oauth2/revoke_token/") return ByteArray(0)
        if (request.token != accessToken) throw error(401)
        val game = Regex("/games/(\\d+)/").find(path)?.let { match -> games.find { it.id == match.groupValues[1].toLong() } ?: throw error(404) }
        return when {
            path == "/api/v1/me/" -> """{"id": 7, "username": "Me"}"""
            path.startsWith("/api/v1/players/7/games/?ended__isnull=true&page_size=50&page=") -> {
                val page = path.substringAfterLast("=").toInt()
                val rows = games.filter { it.phase != "finished" }.chunked(50)
                JSONObject().put("results", JSONArray(rows.getOrElse(page - 1) { emptyList() }.map { it.row() }))
                    .put("next", if (page < rows.size) "https://example.com/" else JSONObject.NULL).toString()
            }
            path.endsWith("/state/") -> game!!.state().toString()
            path.endsWith("/move/") -> {
                val move = JSONObject(request.body!!).getString("move")
                play(game!!, Point(move[0] - 'a', move[1] - 'a'))
            }
            path.endsWith("/pass/") -> play(game!!, null)
            else -> game!!.detail().toString()
        }.toByteArray()
    }

    private fun play(game: FakeGame, point: Point?): String {
        if (game.turn != 7) throw error(400, "Not your turn")
        game.moves += point
        return "{}"
    }

    private fun newTokens(fields: Map<String, String>): ByteArray {
        if (fields["client_id"] != "client") throw error(401)
        when (fields["grant_type"]) {
            "authorization_code" -> if (fields["code"] != "good") throw error(400, "invalid_grant")
            else -> if (fields["refresh_token"] != refreshToken) throw error(400, "invalid_grant")
        }
        tokens++
        accessToken = "access-$tokens"
        refreshToken = "refresh-$tokens"
        return """{"access_token": "$accessToken", "refresh_token": "$refreshToken", "expires_in": $life}""".toByteArray()
    }

    fun fields(request: Request) =
        request.body!!.split("&").associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8") }
}
