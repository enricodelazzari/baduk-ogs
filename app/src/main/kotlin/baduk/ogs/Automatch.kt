package baduk.ogs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** After a cancellation, how long a game that began in the meantime can still arrive. */
private const val GRACE_MILLIS = 3000L

/** Up to how many ranks weaker or stronger the opponent can be. */
private const val RANK_DISTANCE = 3

/** A game slower than this for each move, in seconds, is not live. */
private const val LIVE_SECONDS = 3600

val Speeds = listOf("blitz", "rapid", "live")

/** Finds an opponent for a live game: OGS chooses who, and the exact times. The game is ranked. */
class Automatch(
    private val connection: LiveConnection,
    private val scope: CoroutineScope,
    /** With the game when it is found, or what went wrong when it fails. */
    private val onChange: (state: String, gameId: Long, OgsException?) -> Unit,
) : LiveConnection.Listener {

    private class Search(val size: Int, val speed: String) {
        val id = UUID.randomUUID().toString()
        /** On which connection it was sent, or 0. */
        var sentOn = 0
        var isCancelled = false
    }

    private var search: Search? = null
    private var grace: Job? = null

    /** The games in progress that OGS told of before it knew of the search. */
    private val oldGames = mutableSetOf<Long>()

    /** While it is so it needs the connection, also for a moment after a cancellation. */
    val isOn get() = search != null

    fun find(size: Int, speed: String) {
        if (search?.isCancelled == false) return
        end()
        search = Search(size, speed)
        onChange("searching", 0, null)
        connection.add(this)
    }

    /** A game that begins just before this must be played all the same: only the next change says how it ended. */
    fun cancel() {
        val search = search?.takeUnless { it.isCancelled } ?: return
        search.isCancelled = true
        if (!sendCancel(search)) return finish("cancelled")
        grace = scope.launch {
            delay(GRACE_MILLIS)
            if (this@Automatch.search == search) finish("cancelled")
        }
    }

    /** Until a cancelled search has an outcome. */
    suspend fun awaitEnd() {
        while (isOn) delay(50)
    }

    /** Nobody is there any more to play. */
    fun abandon() {
        search?.let(::sendCancel)
        end()
    }

    private fun sendCancel(search: Search) =
        search.sentOn == connection.number && connection.send("automatch/cancel", JSONObject().put("uuid", search.id))

    private fun end() {
        grace?.cancel()
        grace = null
        search = null
        oldGames.clear()
        connection.remove(this)
    }

    private fun finish(state: String, gameId: Long = 0, error: OgsException? = null) {
        end()
        onChange(state, gameId, error)
    }

    override fun onState(state: LiveConnection.State) {
        val search = search ?: return
        when (state) {
            LiveConnection.State.READY -> if (!search.isCancelled) {
                // With the same name, so that after a lost connection it does not become two.
                search.sentOn = connection.number
                connection.send("automatch/find_match", preferences(search)) { _, error -> if (error != null) fail(search, error) }
            }
            LiveConnection.State.GUEST, LiveConnection.State.CLOSED ->
                if (search.isCancelled) finish("cancelled") else finish("failed", 0, connection.problem)
            LiveConnection.State.CONNECTING -> {}
        }
    }

    private fun fail(search: Search, error: String) {
        if (this.search == search && !search.isCancelled) finish("failed", 0, OgsException(Problem.BAD_ANSWER, error))
    }

    override fun onEvent(name: String, data: Any?) {
        val search = search ?: return
        val json = data as? JSONObject
        when (name) {
            "automatch/start" -> {
                val gameId = json?.optLong("game_id") ?: 0
                if (json?.text("uuid") == search.id && gameId > 0) finish("found", gameId)
            }
            "automatch/cancel" -> if (json?.text("uuid") == search.id) finish("cancelled")
            "active_game" -> readActive(search, json ?: return)
            "ERROR" -> if (data != null) fail(search, errorText(data))
        }
    }

    /** If the game began while there was no connection, only this tells. */
    private fun readActive(search: Search, game: JSONObject) {
        val id = game.optLong("id")
        if (search.sentOn == 0) oldGames += id
        val isLive = game.optInt("time_per_move", Int.MAX_VALUE) < LIVE_SECONDS
        if (id <= 0 || id in oldGames || !isLive || game.optInt("move_number") > 1 || game.text("phase") == "finished") return
        sendCancel(search)
        finish("found", id)
    }

    private fun preferences(search: Search): JSONObject {
        // Accepting both kinds of clock an opponent is found sooner.
        val options = listOf("byoyomi", "fischer").map { system ->
            JSONObject().put("size", "${search.size}x${search.size}").put("speed", search.speed).put("system", system)
        }
        return JSONObject().put("uuid", search.id).put("size_speed_options", JSONArray(options))
            .put("lower_rank_diff", RANK_DISTANCE).put("upper_rank_diff", RANK_DISTANCE)
            .put("rules", JSONObject().put("condition", "required").put("value", "japanese"))
            .put("handicap", JSONObject().put("condition", "preferred").put("value", "enabled"))
    }
}
