package baduk.ogs

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.content.pm.Signature
import android.os.Process
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import baduk.ogs.FakeAccountSite.FakeChallenge
import baduk.ogs.FakeAccountSite.FakeGame
import baduk.ogs.link.OgsLink
import baduk.ogs.link.OgsListener
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBinder
import org.robolectric.shadows.ShadowLooper
import java.io.File

/** The service as Baduk uses it, with an invented site. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LinkTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val site = FakeAccountSite()
    private val live = FakeLive()
    private val service = Robolectric.buildService(LinkService::class.java)
    private lateinit var link: OgsLink
    private val events = mutableListOf<Pair<String, JSONObject>>()
    private val examples = JSONObject(File("src/test/resources/examples.json").readText())

    @Before
    fun prepare() {
        for (name in listOf("account", "turns")) context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        site.signIn(context)
        shadowOf(context.packageManager).run {
            getInternalMutablePackageInfo(context.packageName).signatures = arrayOf(Signature("abcd"))
            setPackagesForUid(Process.myUid(), context.packageName)
        }
        link = OgsLink.Stub.asInterface(service.create().get().onBind(Intent("baduk.ogs.link.OgsLink")))
        link.listen(object : OgsListener.Stub() {
            override fun onEvent(event: String, json: String) {
                synchronized(events) { events += event to JSONObject(json) }
            }
        })
    }

    @After
    fun close() {
        service.destroy()
    }

    private fun call(command: String, json: String = "{}") = JSONObject(link.call(command, json))

    private fun problem(command: String, json: String = "{}"): String =
        call(command, json).also { assertLike("error", it) }.getJSONObject("error").getString("problem")

    private fun waitFor(what: String, isTrue: () -> Boolean) {
        val end = System.nanoTime() + 8_000_000_000
        while (!isTrue()) {
            check(System.nanoTime() < end) { "$what: ${synchronized(events) { events.toList() }} ${live.names()}" }
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
        }
    }

    /** Waits for an event like this, also among the past ones, and forgets those until it. */
    private fun next(event: String, isRight: (JSONObject) -> Boolean = { true }): JSONObject {
        lateinit var found: JSONObject
        waitFor(event) {
            synchronized(events) {
                val index = events.indexOfFirst { (name, json) -> name == event && isRight(json) }
                if (index >= 0) {
                    found = events[index].second
                    events.subList(0, index + 1).clear()
                }
                index >= 0
            }
        }
        return found
    }

    // As Baduk expects them

    private fun kind(value: Any?) = when (value) {
        null, JSONObject.NULL -> "null"
        is Number -> "number"
        is JSONObject -> "object"
        is JSONArray -> "array"
        else -> value.javaClass.simpleName
    }

    private fun assertLike(example: String, answer: JSONObject) = assertLike(example, examples.getJSONObject(example), answer)

    private fun assertLike(where: String, example: Any?, answer: Any?) {
        // One of the two games has it, and the other does not.
        if (kind(example) == "null" || kind(answer) == "null") return
        assertEquals(where, kind(example), kind(answer))
        if (example is JSONObject) {
            assertEquals(where, example.keys().asSequence().toSortedSet(), (answer as JSONObject).keys().asSequence().toSortedSet())
            for (key in example.keys()) assertLike("$where.$key", example.get(key), answer.get(key))
        } else if (example is JSONArray && example.length() > 0) {
            for (index in 0 until (answer as JSONArray).length()) assertLike("$where[$index]", example.get(0), answer.get(index))
        }
    }

    private fun JSONObject.list(name: String): List<JSONObject> = objects(name)

    @Test
    fun isOnlyForBaduk() {
        assertEquals(1, link.version())
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES)
        val name = "io.github.enricodelazzari.baduk.permission.OGS"
        val permission = info.permissions!!.single { it.name == name }
        assertEquals(PermissionInfo.PROTECTION_SIGNATURE, permission.protection)
        assertEquals(name, info.services!!.single { it.name == LinkService::class.java.name }.permission)
        // Another app, which would have the permission somehow.
        val other = PackageInfo().apply {
            packageName = "com.example.other"
            signatures = arrayOf(Signature("ef"))
        }
        shadowOf(context.packageManager).run {
            installPackage(other)
            setPackagesForUid(12_345, other.packageName)
        }
        ShadowBinder.setCallingUid(12_345)
        try {
            for (use in listOf({ link.version() }, { link.call("account", "{}") }, { link.listen(null) })) {
                assertThrows(SecurityException::class.java) { use() }
            }
        } finally {
            ShadowBinder.reset()
        }
    }

    @Test
    fun saysWhoTheUserIs() {
        val account = call("account")
        assertLike("account", account)
        assertEquals("""{"id":7,"name":"Me","rank":22}""", account.getJSONObject("user").toString())
        val count = site.asked().size
        call("account")
        assertEquals(count, site.asked().size)
        for (secret in listOf("access", "refresh", "jwt")) assertFalse(secret in account.toString())

        call("signOut")
        next("signedOut")
        val out = call("account")
        assertFalse(out.getBoolean("signedIn"))
        assertTrue(out.isNull("user"))
        for (command in listOf("overview", "openChallenges")) assertEquals(command, "SIGNED_OUT", problem(command))
        assertEquals("SIGNED_OUT", problem("watchGame", """{"id": 5}"""))
        waitFor("revoked") { site.asked().last() == "POST /oauth2/revoke_token/" }
    }

    @Test
    fun strangeCommandsAreErrors() {
        assertEquals("BAD_ANSWER", problem("dance"))
        assertEquals("BAD_ANSWER", problem("overview", "x"))
        assertEquals("BAD_ANSWER", problem("watchGame"))
        assertEquals("BAD_ANSWER", problem("findMatch", """{"size": 9, "speed": "slow"}"""))
        assertEquals("CHALLENGE_TAKEN", problem("accept", """{"key": "open-99"}"""))
        assertEquals("MOVE_REFUSED", problem("act", """{"id": 5, "kind": "resign"}"""))
        assertEquals("MOVE_REFUSED", problem("act", """{"id": 5, "kind": "dance"}"""))
        assertEquals("MOVE_REFUSED", problem("act", """{"id": 5, "kind": "move", "moveNumber": 0, "point": [-1, 40]}"""))
    }

    @Test
    fun showsTheGamesAndTheChallenges() {
        site.games += FakeGame(1, "Ada", moves = mutableListOf(Point(2, 2)))
        site.games += FakeGame(2, "Bo", moves = mutableListOf(Point(2, 2), Point(3, 3)))
        site.games += FakeGame(3, "Cy", speed = "live", isBlack = false)
        site.challenges += FakeChallenge(4, "Dan", isDirect = true)
        site.challenges += FakeChallenge(5, "Me", color = "black")
        val overview = call("overview")
        assertLike("overview", overview)
        // First where the user has to move.
        val games = overview.list("games")
        assertEquals(listOf(2L, 1L, 3L), games.map { it.getLong("id") })
        assertEquals(listOf(true, false, false), games.map { it.getBoolean("isUserTurn") })
        assertEquals(listOf(false, false, true), games.map { it.getBoolean("isLive") })
        assertEquals("[[2,2],[3,3]]", games[0].getJSONArray("moves").toString())
        assertTrue(games[0].getLong("timeLeft") in 50 * HOUR..51 * HOUR)
        val received = overview.list("received").single()
        assertEquals(listOf<Any>("direct-4", true, false), listOf("key", "canAccept", "isOwn").map(received::get))
        val waiting = overview.list("waiting").single()
        assertEquals(listOf<Any>("open-5", false, true, "black"), listOf("key", "canAccept", "isOwn", "color").map(waiting::get))

        // Not again so soon, unless something was done.
        val count = site.asked().size
        call("overview")
        assertEquals(count, site.asked().size)
        call("remove", """{"key": "open-5"}""")
        assertEquals(0, call("overview").list("waiting").size)
        assertEquals(1, site.deletes().size)
    }

    @Test
    fun beginsAGame() {
        call("newChallenge", """{"opponent": null, "size": 13, "days": 3, "ranked": false, "color": "white", "rules": "chinese"}""")
        val sent = JSONObject(site.requests.last { it.method == "POST" }.body!!)
        assertEquals(NewGame(13, 3, false, "white", "chinese").json().toString(), sent.toString())
        assertEquals(13, call("overview").list("waiting").single().getInt("width"))
        ogs = FakeSite().apply { answers["players/?username=me"] = { """{"results": [{"id": 7, "username": "Me"}]}""" } }.ogs
        assertEquals("YOURSELF", problem("newChallenge", """{"opponent": "me"}"""))

        // The answer is lost: the lists tell what happened.
        site.surprises["POST /api/v1/challenges/"] = { throw OgsException(Problem.NO_ANSWER) }
        assertEquals("CHALLENGE_NOT_RECEIVED", problem("newChallenge"))
        site.surprises["POST /api/v1/challenges/"] = {
            site.add(site.requests.last())
            throw OgsException(Problem.NO_ANSWER)
        }
        call("overview")
        assertEquals("{}", call("newChallenge").toString())
        site.surprises["POST /api/v1/challenges/"] = { throw site.error(400, "Too many") }
        assertEquals("CHALLENGE_REFUSED", problem("newChallenge"))

        site.surprises.clear()
        site.challenges += FakeChallenge(4, "Dan", isDirect = true)
        call("overview")
        val accepted = call("accept", """{"key": "direct-4"}""")
        assertLike("accepted", accepted)
        assertEquals(1004L, accepted.getLong("gameId"))
        assertEquals("CHALLENGE_TAKEN", problem("accept", """{"key": "direct-4"}"""))
        assertEquals(listOf(1004L), call("overview").list("games").map { it.getLong("id") })
    }

    @Test
    fun showsTheOpenChallenges() {
        live.seeks = JSONArray(listOf(seek(8), seek(9) { put("min_rank", 30) }, seek(10) { put("time_control_parameters", "?") }))
        site.challenges += FakeChallenge(8, "Ada", ranking = 20.4)
        val open = call("openChallenges")
        assertLike("openChallenges", open)
        val challenge = open.list("challenges").single()
        assertEquals(listOf("open-8", true, "white", 9), listOf("key", "isLive", "color", "width").map(challenge::get))
        assertEquals("""{"system":"fischer","main":120000,"step":7000,"max":300000,"count":0,"pausedOnWeekends":false}""", challenge.getJSONObject("time").toString())
        assertEquals(1, open.getInt("notUnderstood"))
        assertTrue("\"challenge_id\":10" in open.getString("details"))
        assertEquals("connected", next("connection") { it.getString("state") != "connecting" }.getString("state"))
        next("challengesChanged")

        assertEquals(1008L, call("accept", """{"key": "open-8"}""").getLong("gameId"))
        // A live game cannot begin if the user cannot play it.
        site.challenges += FakeChallenge(8, "Ada")
        live.userId = -9
        live.drop()
        next("connection") { it.getString("state") == "refused" }
        call("openChallenges")
        assertEquals("LIVE_UNAVAILABLE", problem("accept", """{"key": "open-8"}"""))
        assertEquals(1, site.posts().size)
    }

    @Test
    fun withoutTheSocketThereAreStillOpenChallenges() {
        live.isReachable = false
        site.challenges += FakeChallenge(4, "Dan")
        site.strangeRows += JSONObject().put("id", 6).put("game", JSONObject())
        val open = call("openChallenges")
        assertEquals(listOf("open-4"), open.list("challenges").map { it.getString("key") })
        assertEquals(1, open.getInt("notUnderstood"))
        val connection = next("connection") { !it.isNull("error") }
        assertLike("connection", connection)
        assertEquals("NO_CONNECTION", connection.getJSONObject("error").getString("problem"))
    }

    @Test
    fun playsALiveGame() {
        live.drift = 5_000
        live.games[102] = gameData(102, at = System.currentTimeMillis() - 5_000 - 10_000, moves = arrayOf(2 to 2, 6 to 6))
        call("findMatch", """{"size": 9, "speed": "rapid"}""")
        assertEquals("searching", next("match").getString("state"))
        waitFor("search") { "automatch/find_match" in live.names() }
        live.event("automatch/start", JSONObject().put("uuid", live.last("automatch/find_match").getString("uuid")).put("game_id", 102))
        val match = next("match")
        assertLike("match", match)
        assertEquals("""{"state":"found","gameId":102,"error":null}""", match.toString())

        call("watchGame", """{"id": 102}""")
        val game = next("game")
        assertLike("liveGame", game)
        assertEquals("black", game.getString("turn"))
        assertFalse(game.getBoolean("isStale") || game.getBoolean("canUndo"))
        assertTrue(game.getBoolean("canCancel"))
        val clock = game.getJSONObject("clock")
        assertEquals("black", clock.getString("running"))
        val since = SystemClock.elapsedRealtime() - 10_000
        assertTrue("$clock $since", clock.getLong("since") in since - 1_000..since + 1_000)
        assertEquals("""{"main":300000,"periods":5,"period":30000,"stones":0}""", clock.getJSONObject("black").toString())

        assertEquals("{}", call("act", """{"id": 102, "kind": "move", "moveNumber": 2, "point": [6, 2]}""").toString())
        next("game") { it.getString("colors") == "bwb" && it.getBoolean("canUndo") }
        call("act", """{"id": 102, "kind": "requestUndo"}""")
        val asked = next("game") { !it.isNull("undoRequestedAt") }
        assertLike("liveGame", asked)
        assertEquals("black", asked.getString("undoRequestedBy"))
        assertEquals("MOVE_REFUSED", problem("act", """{"id": 102, "kind": "move", "moveNumber": 2, "point": [1, 1]}"""))
        call("act", """{"id": 102, "kind": "pass", "moveNumber": 3}""").let { assertEquals("MOVE_REFUSED", it.getJSONObject("error").getString("problem")) }

        live.drop()
        assertTrue(next("game") { it.getBoolean("isStale") }.isNull("undoRequestedAt").not())
        next("connection") { it.getString("state") == "connected" }
        next("game") { !it.getBoolean("isStale") }
        call("act", """{"id": 102, "kind": "resign"}""")
        val over = next("game") { it.getString("phase") == "finished" }
        assertLike("liveGame", over)
        assertEquals("""{"winner":"white","outcome":"Resignation"}""", over.getJSONObject("result").toString())
        assertTrue(over.isNull("clock"))
        call("unwatchGame", """{"id": 102}""")
        assertTrue(live.isOpen)
    }

    @Test
    fun countsAGameOfCorrespondence() {
        val data = gameData(103, "correspondence", System.currentTimeMillis(), 2 to 2, 6 to 6, -1 to -1, -1 to -1).put("phase", REMOVAL).put("removed", "gg")
        data.getJSONObject("clock").put("stone_removal_expiration", System.currentTimeMillis() + 300_000)
        data.put("score", JSONObject("""{"white": {"total": 40.5, "scoring_positions": "ggaa"}, "black": {"total": 30, "scoring_positions": "bb"}}"""))
        data.getJSONObject("players").getJSONObject("white").put("accepted_stones", "gg")
        live.games[103] = data
        call("watchGame", """{"id": 103}""")
        val game = next("game")
        assertLike("removalGame", game)
        assertEquals("[[6,6]]", game.getJSONArray("removed").toString())
        assertEquals("[\"white\"]", game.getJSONArray("removedAcceptedBy").toString())
        assertEquals(40.5, game.getJSONObject("score").getDouble("white"), 0.0)
        assertTrue(game.isNull("turn") && game.getJSONObject("clock").isNull("running"))
        call("act", """{"id": 103, "kind": "setRemoved", "stones": [[2, 2]], "removed": true}""")
        next("game") { it.getJSONArray("removed").toString() == "[[2,2]]" }
        call("act", """{"id": 103, "kind": "acceptRemoved", "stones": [[2, 2]]}""")
        assertEquals("[\"black\"]", next("game") { it.getJSONArray("removedAcceptedBy").length() == 1 }.getJSONArray("removedAcceptedBy").toString())
        call("act", """{"id": 103, "kind": "rejectRemoved"}""")
        next("game") { it.getString("phase") == "play" }

        // Nothing needs the connection any more.
        call("unwatchGame", """{"id": 103}""")
        waitFor("closed") { !live.isOpen }
    }

    @Test
    fun cancelsTheSearch() {
        call("findMatch", """{"size": 19, "speed": "live"}""")
        waitFor("search") { "automatch/find_match" in live.names() }
        call("cancelMatch")
        assertEquals("cancelled", next("match") { it.getString("state") != "searching" }.getString("state"))
        waitFor("closed") { !live.isOpen }

        // Baduk is no longer there.
        call("findMatch", """{"size": 19, "speed": "live"}""")
        waitFor("search") { live.names().count { it == "automatch/find_match" } == 2 }
        link.listen(null)
        waitFor("closed") { !live.isOpen }
        assertEquals(2, live.names().count { it == "automatch/cancel" })
        assertFalse(call("account").has("error"))
    }

    @Test
    fun tellsWhenAGameChangesElsewhere() {
        site.games += FakeGame(1, "Ada", moves = mutableListOf(Point(2, 2)))
        call("overview")
        live.games[5] = gameData(5, at = 0)
        call("watchGame", """{"id": 5}""")
        next("game")
        fun active(moves: Int) = live.event("active_game", JSONObject().put("id", 1).put("phase", "play").put("move_number", moves))
        call("overview")
        active(1)
        active(2)
        next("overviewChanged")
        val count = site.asked().size
        call("overview")
        assertTrue(site.asked().size > count)
        assertEquals(0, synchronized(events) { events.count { it.first == "overviewChanged" } })
    }

    @Test
    fun givesOnlyFinishedGames() {
        val game = FakeGame(1, "Ada").also { site.games += it }
        assertEquals("NOT_FINISHED", problem("sgf", """{"id": 1}"""))
        assertFalse(site.asked().any { "sgf" in it })
        game.phase = "finished"
        val sgf = call("sgf", """{"id": 1}""")
        assertLike("sgf", sgf)
        assertEquals("(;GM[1]SZ[9])", sgf.getString("sgf"))
        assertEquals(1_772_713_212_000, sgf.getLong("endedAt"))
    }

    @Test
    fun switchesTheNotifications() {
        assertLike("notifications", call("notifications"))
        assertFalse(call("notifications").getBoolean("on"))
        assertTrue(call("notifications", """{"on": true}""").getBoolean("on"))
        assertTrue(TurnWatch(context).isOn)
        assertFalse(call("notifications", """{"on": false}""").getBoolean("on"))
        // Each one by itself.
        assertTrue(call("notifications", """{"chat": true}""").run { getBoolean("chat") && !getBoolean("on") })
        assertTrue(call("notifications", """{"on": false}""").getBoolean("chat"))
        call("signOut")
        assertFalse(TurnWatch(context).isChatOn)
        assertEquals("SIGNED_OUT", problem("notifications", """{"chat": true}"""))
        site.signIn(context)
        shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        assertFalse(call("notifications", """{"chat": true}""").getBoolean("chat"))
        assertEquals("""{"on":false,"permitted":false,"chat":false}""", call("notifications", """{"on": true}""").toString())
    }

    /** What the user has seen in Baduk is not told. */
    @Test
    fun whatIsInBadukIsSeen() {
        site.games += FakeGame(1, "Ada", moves = mutableListOf(Point(2, 2), Point(3, 3)))
        site.challenges += FakeChallenge(4, "Dan", isDirect = true)
        call("notifications", """{"on": true}""")
        call("overview")
        TurnWatch(context).check()
        assertEquals(0, shadowOf(context.getSystemService(NotificationManager::class.java)).size())
    }

    @Test
    fun talksDuringAGame() {
        live.games[103] = gameData(103, "correspondence", at = System.currentTimeMillis(), 2 to 2, 6 to 6)
        live.chats[103] = mutableListOf(chatLine("a", "Hi"), chatLine("b", "Look", by = 9, channel = "spectator"))
        call("notifications", """{"chat": true}""")
        call("watchGame", """{"id": 103}""")
        assertTrue(next("game") { it.getBoolean("canChat") }.getBoolean("canChat"))
        val whole = next("chat") { it.getJSONArray("lines").length() > 0 }
        assertLike("chat", whole)
        assertTrue(whole.getBoolean("isWhole"))
        whole.list("lines").single().run {
            assertTrue(getBoolean("isOpponent") && !getBoolean("isOwn"))
            assertEquals(1_770_000_000_000, getLong("at"))
        }
        assertEquals("{}", call("act", """{"id": 103, "kind": "chat", "text": "Hello!", "moveNumber": 2}""").toString())
        next("chat") { !it.getBoolean("isWhole") }.list("lines").single().run {
            assertEquals("Hello!", getString("text"))
            assertTrue(getBoolean("isOwn"))
        }
        assertEquals("CHAT_REFUSED", problem("act", """{"id": 103, "kind": "chat", "text": " "}"""))

        // What Baduk was told is not told again when the game is no longer on the screen.
        site.games += FakeGame(103, "Ada", moves = mutableListOf(Point(2, 2)))
        live.write(103, chatLine("c", "Nice move", at = System.currentTimeMillis() / 1000 + 60))
        next("chat") { it.toString().contains("Nice move") }
        call("unwatchGame", """{"id": 103}""")
        TurnWatch(context).check()
        assertEquals(0, shadowOf(context.getSystemService(NotificationManager::class.java)).size())
    }
}
