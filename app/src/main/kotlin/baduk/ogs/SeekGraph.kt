package baduk.ogs

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** How long the first list can take, also when it must connect. */
private const val LIST_MILLIS = 10_000L

/** The open [challenges]; [strange] has what came for those that could not be understood. */
class OpenChallenges(val challenges: List<Challenge>, val strange: List<String>)

/** The challenges that anyone can accept, as they come and go, while it is on. */
class SeekGraph(private val connection: LiveConnection, private val onChange: () -> Unit) : LiveConnection.Listener {

    private val challenges = mutableMapOf<Long, Challenge>()
    private val strange = mutableMapOf<Long, String>()
    private var isOld = true
    private var arrived = CompletableDeferred<Unit>()

    var isOn = false
        private set

    fun start() {
        if (isOn) return
        isOn = true
        isOld = true
        arrived = CompletableDeferred()
        connection.add(this)
    }

    fun stop() {
        if (!isOn) return
        isOn = false
        connection.remove(this)
        connection.send("seek_graph/disconnect", CHANNEL)
        arrived.complete(Unit)
        clear()
    }

    /** What is open now, or null when the site did not say it in time. */
    suspend fun list(): OpenChallenges? {
        withTimeoutOrNull(LIST_MILLIS) { arrived.await() } ?: return null
        return if (isOn && !isOld) OpenChallenges(challenges.values.toList(), strange.values.toList()) else null
    }

    private fun clear() {
        challenges.clear()
        strange.clear()
    }

    override fun onState(state: LiveConnection.State) {
        isOld = true
        // Who the user is does not matter for these.
        if (!connection.isConnected) {
            // It can take long: nobody waits for it.
            if (connection.problem != null) arrived.complete(Unit)
            return
        }
        if (arrived.isCompleted) arrived = CompletableDeferred()
        connection.send("seek_graph/connect", CHANNEL)
    }

    override fun onEvent(name: String, data: Any?) {
        if (name != "seekgraph/global") return
        // The first message after connecting has them all.
        if (isOld) clear()
        isOld = false
        val messages = data as? JSONArray ?: JSONArray().put(data)
        for (index in 0 until messages.length()) read(messages.optJSONObject(index) ?: continue)
        arrived.complete(Unit)
        onChange()
    }

    private fun read(message: JSONObject) {
        val id = message.optLong("challenge_id")
        challenges -= id
        strange -= id
        if (id <= 0 || message.has("delete") || message.has("game_started") || message.optBoolean("invite_only")) return
        // Null for the games in teams.
        val challenge = parseSeek(message) ?: return
        if (challenge.terms == null) strange[id] = message.toString().take(300) else challenges[id] = challenge
    }

    private companion object {
        val CHANNEL: JSONObject get() = JSONObject().put("channel", "global")
    }
}
