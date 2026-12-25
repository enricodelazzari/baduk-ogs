package baduk.ogs

import baduk.ogs.LiveConnection.State
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

const val START = 1_770_000_000_000L

/** With an invented site and an invented time. */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveWorld(val test: TestScope) {
    val now get() = START + test.currentTime
    val live = FakeLive { now }
    var identities = 0
    var identify = { LiveIdentity(Player(7, "Me"), 7, "jwt-secret") }
    val connection = LiveConnection(
        test.backgroundScope, { identities++; identify() }, StandardTestDispatcher(test.testScheduler), { now },
    )
    val states = mutableListOf<State>()

    fun pass(millis: Long) {
        test.advanceTimeBy(millis)
        test.runCurrent()
    }

    fun open() {
        connection.add(object : LiveConnection.Listener {
            override fun onState(state: State) {
                states += state
            }
        })
        connection.open()
        test.runCurrent()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveConnectionTest {

    private fun world(block: LiveWorld.() -> Unit) = runTest { LiveWorld(this).block() }

    @Test
    fun saysWhoTheUserIs() = world {
        open()
        assertEquals(listOf(State.CONNECTING, State.READY), states)
        assertEquals("wss://online-go.com/socket", live.urls.single())
        val data = live.last("authenticate")
        assertEquals(listOf("jwt-secret", "Baduk OGS", BuildConfig.VERSION_NAME), listOf("jwt", "client", "client_version").map(data::getString))
        assertTrue(data.getString("device_id").length > 20)
        assertNull(connection.problem)
        // It stays.
        pass(60_000)
        assertEquals(1, live.urls.size)
        connection.close()
        assertFalse(live.isOpen)
        assertEquals(State.CLOSED, states.last())
        pass(60_000)
        assertEquals(1, live.urls.size)
    }

    @Test
    fun noticesWhenItIsOnlyAGuest() = world {
        live.userId = -99
        open()
        assertEquals(State.GUEST, connection.state)
        assertEquals(Problem.LIVE_UNAVAILABLE, connection.problem!!.problem)
        assertFalse("secret" in connection.problem!!.details!!)
        // Trying again asks again who the user is.
        live.userId = 7
        connection.open()
        assertEquals(State.GUEST, connection.state)
        connection.retry()
        pass(0)
        assertEquals(State.READY, connection.state)
        assertEquals(2, identities)

        // Without an answer, the settings of the site tell it.
        live.surprises["authenticate"] = {}
        identify = { LiveIdentity(Player(7, "Me"), 0, "jwt-secret") }
        connection.forget()
        connection.open()
        pass(9_000)
        assertEquals(State.CONNECTING, connection.state)
        pass(2_000)
        assertEquals(State.GUEST, connection.state)
        // An error instead of an answer.
        live.surprises["authenticate"] = { live.answer(it, null, JSONObject().put("message", "Bad token")) }
        identify = { LiveIdentity(Player(7, "Me"), 7, "jwt-secret") }
        connection.retry()
        pass(0)
        assertEquals("Bad token", connection.problem!!.details)
    }

    @Test
    fun measuresTheClockOfTheSite() = world {
        live.drift = 90_000
        open()
        assertEquals(90_000L, connection.drift)
        assertEquals(0L, connection.latency)
    }

    @Test
    fun connectsAgainWithoutAskingWhoTheUserIs() = world {
        open()
        live.event("user/jwt", "jwt-newer")
        live.surprises["authenticate"] = { live.answer(it, JSONObject().put("id", 7)) }
        live.drop()
        pass(500)
        assertEquals(State.CONNECTING, states.last())
        assertEquals(Problem.NO_CONNECTION, connection.problem!!.problem)
        assertFalse(connection.send("game/resign", null))
        pass(600)
        assertEquals(State.READY, states.last())
        assertEquals("jwt-newer", live.last("authenticate").getString("jwt"))
        assertEquals(listOf(1, 2), listOf(identities, connection.number))
        assertNull(connection.problem)
    }

    @Test
    fun waitsLongerAndLonger() = world {
        live.isReachable = false
        open()
        pass(35_000)
        // After 1, 2, 4, 8, 16 seconds.
        assertEquals(6, live.urls.size)
        pass(120_000)
        assertEquals(10, live.urls.size)
        // The network is back.
        live.isReachable = true
        connection.hurry()
        pass(0)
        assertEquals(State.READY, connection.state)
        live.drop()
        pass(1_100)
        assertEquals(State.READY, connection.state)
    }

    @Test
    fun noticesTheSilence() = world {
        open()
        live.isSilent = true
        pass(9_000)
        assertEquals(State.READY, connection.state)
        pass(11_500)
        live.isSilent = false
        assertEquals(State.CONNECTING, connection.state)
        pass(2_000)
        assertEquals(State.READY, connection.state)
        // Sooner, if the network has changed.
        live.isSilent = true
        connection.hurry()
        pass(4_100)
        assertEquals(State.CONNECTING, connection.state)
    }

    @Test
    fun stopsWhenTheUserIsSignedOut() = world {
        identify = { throw OgsException(Problem.SIGNED_OUT) }
        open()
        pass(60_000)
        assertEquals(listOf(State.CONNECTING, State.CLOSED), states)
        assertEquals(Problem.SIGNED_OUT, connection.problem!!.problem)
        assertEquals(1, identities)
    }

    @Test
    fun strangeMessagesDoNoHarm() = world {
        open()
        val texts = listOf("", "x", "{}", "[]", "[null]", "[99, 1]", "[\"net/pong\"]", "[\"net/pong\", 5]", "[\"user/jwt\", null]", "[{}, []]")
        for (text in texts) live.raw(text)
        pass(30_000)
        assertEquals(listOf(State.CONNECTING, State.READY), states)
    }

    /** The real WebSocket, with a site on this computer. */
    @Test
    fun speaksThroughAWebSocket() {
        val heard = LinkedBlockingQueue<String>()
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        heard += text
                        if (text == "bye") webSocket.close(1001, "Going away") else webSocket.send("[1,\"$text\"]")
                    }
                }).build(),
            )
            server.enqueue(MockResponse(code = 503))
            server.start()
            val url = server.url("/socket").toString()
            val told = LinkedBlockingQueue<String>()
            fun open() = openWebSocket(url, WireEvents({ told += "open" }, { told += it }, { told += "closed: $it" }))
            fun next() = told.poll(5, TimeUnit.SECONDS)
            val wire = open()
            assertEquals("open", next())
            assertTrue(wire.send("hello"))
            assertEquals("[1,\"hello\"]", next())
            wire.send("bye")
            assertEquals("closed: Closed by the site: 1001 Going away", next())
            assertFalse(wire.send("late"))
            assertEquals(USER_AGENT, server.takeRequest().headers["User-Agent"])
            open()
            assertTrue(next()!!.startsWith("closed: HTTP 503"))
        }
        assertEquals(listOf("hello", "bye"), heard.toList())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SearchesTest {

    private fun world(block: suspend LiveWorld.() -> Unit) = runTest { LiveWorld(this).block() }

    private val told = mutableListOf<String>()

    private fun LiveWorld.automatch() = Automatch(connection, test.backgroundScope) { state, id, error ->
        told += listOfNotNull(state, id.takeIf { it > 0 }, error?.problem).joinToString(" ")
    }

    @Test
    fun findsAnOpponent() = world {
        val automatch = automatch()
        automatch.find(9, "blitz")
        open()
        val asked = live.last("automatch/find_match")
        assertEquals(
            listOf("9x9 blitz byoyomi", "9x9 blitz fischer"),
            asked.objects("size_speed_options").map { "${it.get("size")} ${it.get("speed")} ${it.get("system")}" },
        )
        assertEquals("japanese", asked.getJSONObject("rules").getString("value"))
        live.event("automatch/entry", asked)
        live.event("automatch/start", JSONObject().put("uuid", "another").put("game_id", 4))
        // After a lost connection it is the same search.
        live.drop()
        pass(1_100)
        assertEquals(asked.getString("uuid"), live.last("automatch/find_match").getString("uuid"))
        assertEquals(listOf("searching"), told)
        assertTrue(automatch.isOn)
        live.event("automatch/start", JSONObject().put("uuid", asked.getString("uuid")).put("game_id", 5))
        pass(0)
        assertEquals("found 5", told.last())
        assertFalse(automatch.isOn)
    }

    @Test
    fun cancelsTheSearch() = world {
        val automatch = automatch()
        open()
        automatch.find(19, "live")
        automatch.cancel()
        pass(0)
        assertEquals(listOf("searching", "cancelled"), told)

        // The game had just begun: it must be played.
        live.surprises["automatch/cancel"] = {}
        automatch.find(19, "live")
        automatch.cancel()
        pass(1_000)
        live.event("automatch/start", JSONObject().put("uuid", live.last("automatch/find_match").getString("uuid")).put("game_id", 6))
        pass(0)
        assertEquals("found 6", told.last())

        automatch.find(19, "live")
        automatch.cancel()
        pass(3_100)
        assertEquals("cancelled", told.last())
        // Without a connection nobody has to know.
        connection.close()
        connection.open()
        automatch.find(13, "rapid")
        automatch.cancel()
        assertEquals("cancelled", told.last())
        pass(0)
        assertEquals(3, live.names().count { it == "automatch/find_match" })
    }

    @Test
    fun aGameBegunWithoutConnectionIsFound() = world {
        val automatch = automatch()
        fun active(id: Long, moves: Int = 0, seconds: Int = 30) =
            JSONObject().put("id", id).put("move_number", moves).put("phase", "play").put("time_per_move", seconds)
        automatch.find(9, "live")
        // These were there before.
        live.surprises["authenticate"] = {
            live.event("active_game", active(3))
            live.answer(it, JSONObject().put("id", 7))
        }
        open()
        live.drop()
        pass(1_100)
        live.event("active_game", active(20, seconds = 90_000))
        live.event("active_game", active(21, moves = 40))
        pass(0)
        assertEquals(listOf("searching"), told)
        live.event("active_game", active(22))
        pass(0)
        assertEquals("found 22", told.last())
    }

    @Test
    fun saysWhyItCannotSearch() = world {
        val automatch = automatch()
        live.userId = -9
        automatch.find(9, "live")
        open()
        assertEquals("failed LIVE_UNAVAILABLE", told.last())
        live.userId = 7
        connection.retry()
        automatch.find(9, "live")
        pass(0)
        live.event("ERROR", "You are banned")
        pass(0)
        assertEquals("failed BAD_ANSWER", told.last())
        live.surprises["automatch/find_match"] = { live.answer(it, null, "No") }
        automatch.find(9, "live")
        pass(0)
        assertEquals("failed BAD_ANSWER", told.last())
        assertFalse(automatch.isOn)
    }

    @Test
    fun followsTheOpenChallenges() = world {
        var changes = 0
        val graph = SeekGraph(connection) { changes++ }
        live.seeks = JSONArray(listOf(seek(1), seek(2) { put("time_control_parameters", JSONObject().put("system", "new")) }, seek(3) { put("rengo", true) }))
        // As a guest too.
        live.userId = -9
        graph.start()
        open()
        val first = graph.list()!!
        val challenge = first.challenges.single()
        assertEquals("open-1", challenge.key)
        assertEquals(Player(8, "Ada", 20), challenge.challenger)
        assertEquals(listOf<Any>(5, 38, 1001L), listOf(challenge.minRank, challenge.maxRank, challenge.gameId))
        assertEquals(true, challenge.isBlack(Player(8, "Ada")))
        challenge.terms!!.run {
            assertTrue(isLive && !isRanked)
            assertEquals(listOf(120L, 7L, 300L), listOf(time.main, time.step, time.max))
            assertNull(handicap)
            assertNull(komi)
        }
        assertEquals(1, first.strange.size)
        assertTrue("\"challenge_id\":2" in first.strange.single())

        live.event("seekgraph/global", JSONArray(listOf(seek(5), JSONObject().put("challenge_id", 1).put("delete", 1), "?")))
        live.event("seekgraph/global", JSONArray(listOf(JSONObject().put("challenge_id", 2).put("game_started", true).put("game_id", 9))))
        pass(0)
        assertEquals(listOf("open-5"), graph.list()!!.challenges.map { it.key })
        assertEquals(0, graph.list()!!.strange.size)
        assertEquals(3, changes)

        // A new connection tells everything again.
        live.seeks = JSONArray(listOf(seek(6)))
        live.drop()
        pass(1_100)
        assertEquals(listOf("open-6"), graph.list()!!.challenges.map { it.key })
        graph.stop()
        assertEquals("seek_graph/disconnect", live.names().last())
        assertNull(SeekGraph(connection) {}.list())
    }
}
