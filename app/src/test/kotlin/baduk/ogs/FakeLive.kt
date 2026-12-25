package baduk.ogs

import org.json.JSONArray
import org.json.JSONObject

/** The invented site of [FakeAccountSite], for what goes through the socket. */
class FakeLive(private val now: () -> Long = System::currentTimeMillis) {

    class Sent(val name: String, val data: JSONObject, val id: Int?)

    /** All that arrived, but the pings. */
    val sent = mutableListOf<Sent>()
    val urls = mutableListOf<String>()

    /** What the socket says of who arrives. */
    var userId = 7L
    var isReachable = true

    /** Open, but nothing arrives. */
    var isSilent = false

    /** How far the clock of the site is behind that of the phone. */
    var drift = 0L

    /** As the site knows them. */
    val games = mutableMapOf<Long, JSONObject>()
    var seeks = JSONArray()

    /** What was written in each game, as [chatLine]. */
    val chats = mutableMapOf<Long, MutableList<JSONObject>>()

    /** What to do instead of the usual answer, by name. */
    val surprises = mutableMapOf<String, (Sent) -> Unit>()

    private var events: WireEvents? = null
    val isOpen get() = events != null

    init {
        openWire = ::open
    }

    private fun open(url: String, events: WireEvents): Wire {
        urls += url
        if (isReachable) {
            this.events = events
            events.onOpen()
        } else {
            events.onClosed("Unreachable")
        }
        return object : Wire {
            override fun send(text: String): Boolean {
                if (this@FakeLive.events !== events) return false
                if (!isSilent) receive(JSONArray(text))
                return true
            }

            override fun close() {
                if (this@FakeLive.events === events) this@FakeLive.events = null
            }
        }
    }

    fun drop() {
        val old = events
        events = null
        old?.onClosed("Dropped")
    }

    fun names() = synchronized(sent) { sent.map { it.name } }

    fun last(name: String) = synchronized(sent) { sent.last { it.name == name }.data }

    fun event(name: String, data: Any?) {
        events?.onText?.invoke(JSONArray().put(name).put(data).toString())
    }

    fun raw(text: String) = events?.onText?.invoke(text)

    fun answer(sent: Sent, answer: Any?, error: Any? = null) {
        if (sent.id != null) events?.onText?.invoke(JSONArray().put(sent.id).put(answer).put(error).toString())
    }

    private fun receive(message: JSONArray) {
        val request = Sent(message.getString(0), message.getJSONObject(1), message.optInt(2).takeIf { it > 0 })
        val data = request.data
        if (request.name == "net/ping") {
            return event("net/pong", JSONObject().put("client", data.getLong("client")).put("server", now() - drift))
        }
        synchronized(sent) { sent += request }
        surprises[request.name]?.let { return it(request) }
        val id = data.optLong("game_id")
        when (request.name) {
            "authenticate" -> answer(request, JSONObject().put("id", if (data.getString("jwt") == "jwt-secret") userId else -5).put("username", "?"))
            "seek_graph/connect" -> event("seekgraph/global", seeks)
            "game/connect" -> games[id]?.let { game ->
                event("game/$id/gamedata", JSONObject("$game"))
                if (!data.getBoolean("chat")) return
                event("game/$id/reset-chats", null)
                for (line in chats[id].orEmpty()) event("game/$id/chat", line)
            }
            "game/chat" -> {
                write(id, chatLine("own-${sent.size}", data.getString("body"), by = 7, at = now() / 1000))
                answer(request, JSONObject.NULL)
            }
            "game/move" -> {
                val point = pointsIn(data.getString("move")).firstOrNull()
                play(id, point)
                answer(request, JSONObject.NULL)
            }
            "game/resign" -> finish(id, "Resignation", 8)
            "game/cancel" -> finish(id, "Cancellation", 0)
            "game/undo/request" -> event("game/$id/undo_requested", JSONObject().put("move_number", data.getInt("move_number")).put("requested_by", 7))
            "game/removed_stones/set" -> event(
                "game/$id/removed_stones",
                JSONObject().put("removed", data.getBoolean("removed")).put("stones", data.getString("stones")).put("all_removed", data.getString("stones")),
            )
            "game/removed_stones/accept" ->
                event("game/$id/removed_stones_accepted", JSONObject().put("player_id", 7).put("stones", data.getString("stones")))
            "game/removed_stones/reject" -> event("game/$id/phase", "play")
            "automatch/cancel" -> event("automatch/cancel", JSONObject().put("uuid", data.getString("uuid")))
        }
    }

    /** Somebody writes. */
    fun write(id: Long, line: JSONObject) {
        chats.getOrPut(id) { mutableListOf() } += line
        event("game/$id/chat", line)
    }

    /** Somebody plays: the clock comes before the move, as on the real site. */
    fun play(id: Long, point: Point?) {
        val game = games.getValue(id)
        val moves = game.getJSONArray("moves")
        val isBlack = moves.length() % 2 == 0
        val move = JSONArray().put(point?.x ?: -1).put(point?.y ?: -1).put(1500).put(JSONObject.NULL)
            .put(JSONObject().put(if (isBlack) "black_clock" else "white_clock", JSONObject()))
        moves.put(move)
        val clock = game.getJSONObject("clock").put("current_player", if (isBlack) 8 else 7).put("last_move", now() - drift)
            .put("expiration", now() - drift + 450_000)
        event("game/$id/clock", JSONObject("$clock"))
        event("game/$id/move", JSONObject().put("game_id", id).put("move_number", moves.length()).put("move", JSONArray("$move")))
    }

    fun finish(id: Long, outcome: String, winner: Long) {
        val game = games.getValue(id).put("phase", FINISHED).put("outcome", outcome).put("winner", winner).put("end_time", 1_770_000_000)
        event("game/$id/gamedata", JSONObject("$game"))
        event("game/$id/phase", FINISHED)
    }
}

/** What the socket tells of a game: player 7, called Me, is Black. */
fun gameData(id: Long, speed: String = "live", at: Long = 0, vararg moves: Pair<Int, Int>): JSONObject = JSONObject(
    """{"game_id": $id, "game_name": "Quick match", "ranked": true, "phase": "play", "width": 9, "height": 9, "rules": "japanese",
    "komi": 6.5, "handicap": 0, "free_handicap_placement": false, "initial_player": "black", "initial_state": {"black": "", "white": ""},
    "players": {"black": {"id": 7, "username": "Me", "rank": 22.3}, "white": {"id": 8, "username": "Ada", "rank": 20.9}},
    "time_control": {"system": "byoyomi", "time_control": "byoyomi", "speed": "$speed", "main_time": 300, "period_time": 30, "periods": 5},
    "moves": ${JSONArray(moves.map { (x, y) -> JSONArray(listOf(x, y, 1500)) })},
    "clock": {"game_id": $id, "current_player": ${if (moves.size % 2 == 0) 7 else 8}, "last_move": $at, "expiration": ${at + 450_000},
      "black_time": {"thinking_time": 300, "periods": 5, "period_time": 30, "period_time_left": 30},
      "white_time": {"thinking_time": 300, "periods": 5, "period_time": 30, "period_time_left": 30}}}""",
)

/** A line of the chat as the socket tells it: player 7 is called Me, 8 is their opponent, the others watch. */
fun chatLine(id: String, body: Any?, by: Long = 8, at: Long = 1_770_000_000, channel: String = "main"): JSONObject = JSONObject()
    .put("channel", channel)
    .put(
        "line",
        JSONObject().put("chat_id", id).put("body", body).put("date", at).put("move_number", 2).put("player_id", by).put("ranking", 20.4)
            .put("username", when (by) { 7L -> "Me"; 8L -> "Ada"; else -> "Zoe" }).put("ui_class", ""),
    )

/** An open challenge as the socket tells it. */
fun seek(id: Long, edit: JSONObject.() -> Unit = {}): JSONObject = JSONObject(
    """{"challenge_id": $id, "game_id": ${id + 1000}, "user_id": 8, "username": "Ada", "rank": 20.4, "min_rank": 5, "max_rank": 38,
    "name": "Friendly Match", "width": 9, "height": 9, "rules": "chinese", "ranked": false, "handicap": -1, "komi": null,
    "challenger_color": "black", "disable_analysis": false, "private": false, "invite_only": false, "rengo": false,
    "time_control_parameters": {"system": "fischer", "time_control": "fischer", "speed": "rapid", "initial_time": 120, "time_increment": 7,
      "max_time": 300, "pause_on_weekends": false}}""",
).apply(edit)
