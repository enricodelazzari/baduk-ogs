package baduk.ogs

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A game on the socket, with an invented site and an invented time. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LiveGameTest {

    private class World(val live: LiveWorld, val site: FakeAccountSite, context: Application) {
        val told = mutableListOf<LiveGame>()
        val news = mutableListOf<ChatNews>()

        /** What Baduk shows, from what it was told. */
        val shown: List<String>
            get() {
                val lines = linkedMapOf<String, ChatLine>()
                for (part in news) {
                    if (part.isWhole) lines.clear()
                    for (line in part.lines) lines[line.id] = line
                    lines -= part.removed.toSet()
                }
                return lines.values.map { "${it.kind} ${it.player.name}: ${it.text}" }
            }
        val game = LiveGame(
            5, Player(7, "Me"), Account(context), live.connection, live.test.backgroundScope, StandardTestDispatcher(live.test.testScheduler),
            { _, chat -> news += chat },
        ) { told += it }
        val fake get() = live.live
        val moves get() = game.game!!.moves

        fun event(name: String, data: Any?) {
            fake.event("game/5/$name", data)
            live.pass(100)
        }

        /** What came of it: "done", or the problem. */
        fun act(act: Act): Deferred<String> = live.test.async {
            try {
                game.act(act)
                "done"
            } catch (e: OgsException) {
                e.problem.name
            }
        }

        fun actNow(act: Act, millis: Long = 100): String {
            val result = act(act)
            live.pass(millis)
            return if (result.isCompleted) result.getCompleted() else "waiting"
        }
    }

    private val context: Application = ApplicationProvider.getApplicationContext()

    private fun world(vararg moves: Pair<Int, Int>, speed: String = "live", isOpen: Boolean = true, block: World.() -> Unit) = runTest {
        val site = FakeAccountSite()
        site.signIn(context)
        val live = LiveWorld(this)
        World(live, site, context).run {
            fake.games[5] = gameData(5, speed, at = START, *moves)
            if (isOpen) {
                live.open()
                game.start()
                live.pass(100)
            }
            block()
        }
    }

    private val mine = Act.Move(2, Point(4, 4))

    @Test
    fun followsTheGame() = world(2 to 2, 6 to 6) {
        assertEquals(JSONObject().put("game_id", 5).put("chat", true).toString(), fake.last("game/connect").toString())
        game.game!!.run {
            assertEquals(listOf(Player(7, "Me", 22), Player(8, "Ada", 20)), listOf(black, white))
            assertTrue(isLive && isRanked && isTurnOf(7) && isCancellable)
            assertEquals(6.5, komi, 0.0)
            assertEquals(listOf(true, false), colors)
        }
        assertTrue(game.isCurrent)
        assertEquals(1, told.size)
        // The clock and the move are told together.
        assertEquals("done", actNow(mine))
        assertEquals(JSONObject().put("game_id", 5).put("move", "ee").toString(), fake.last("game/move").toString())
        assertEquals(2, told.size)
        assertFalse(game.game!!.isTurnOf(7))
        fake.play(5, null)
        live.pass(100)
        assertEquals(listOf(Point(2, 2), Point(6, 6), Point(4, 4), null), moves)
        assertEquals(1, live.identities)

        // What comes twice does not count; when something is missing the whole game is asked again.
        event("move", JSONObject().put("move_number", 4).put("move", JSONArray(listOf(1, 1, 5))))
        assertEquals(4, moves.size)
        assertEquals(1, fake.names().count { it == "game/connect" })
        event("move", JSONObject().put("move_number", 7).put("move", JSONArray(listOf(1, 1, 5))))
        assertEquals(listOf("game/disconnect", "game/connect"), fake.names().takeLast(2))
        assertTrue(game.isCurrent)
        assertEquals(4, moves.size)
        for ((name, data) in listOf("move" to "x", "clock" to 5, "phase" to null, "gamedata" to JSONObject(), "gamedata" to null, "strange" to 1, "removed_stones" to 3)) {
            event(name, data)
        }
        assertEquals(4, moves.size)
        // Of another game.
        fake.event("game/55/move", JSONObject().put("move_number", 5).put("move", JSONArray(listOf(1, 1, 5))))
        live.pass(100)
        assertEquals(4, moves.size)
        live.pass(10_000)
        assertEquals(0, fake.last("game/latency").getInt("latency"))
    }

    @Test
    fun aMoveIsSentOnce() = world(2 to 2, 6 to 6) {
        // The site receives it, but its answer is lost with the connection.
        fake.surprises["game/move"] = {
            fake.drop()
            fake.games[5]!!.getJSONArray("moves").put(JSONArray(listOf(4, 4, 5)))
            fake.games[5]!!.getJSONObject("clock").put("current_player", 8)
        }
        val result = act(mine)
        live.pass(500)
        assertFalse(result.isCompleted || game.isCurrent)
        assertEquals(2, moves.size)
        live.pass(1_000)
        assertEquals("done", result.getCompleted())
        assertEquals(1, fake.names().count { it == "game/move" })
        // Again the same one.
        assertEquals("done", actNow(mine))
        assertEquals(1, fake.names().count { it == "game/move" })
        assertEquals("MOVE_REFUSED", actNow(Act.Move(2, Point(1, 1))))
        assertEquals("MOVE_REFUSED", actNow(Act.Move(3, Point(1, 1))))
        assertEquals(1, fake.names().count { it == "game/move" })
    }

    @Test
    fun aMoveThatWasLostCanBeSentAgain() = world(2 to 2, 6 to 6) {
        // Nothing is said of it: only a new connection tells.
        fake.surprises["game/move"] = {}
        assertEquals("waiting", actNow(mine, 7_900))
        assertEquals(1, fake.urls.size)
        live.pass(1_500)
        assertEquals(2, fake.urls.size)
        assertEquals(1, fake.names().count { it == "game/move" })
        assertTrue(game.isCurrent)
        assertEquals("MOVE_NOT_RECEIVED", act(mine).let { live.pass(9_500); it.getCompleted() })
        fake.surprises.clear()
        assertEquals("done", actNow(mine))

        // The connection does not come back.
        fake.play(5, Point(8, 8))
        live.pass(100)
        fake.surprises["game/move"] = {
            fake.isReachable = false
            fake.drop()
        }
        assertEquals("NO_ANSWER", actNow(Act.Move(4, Point(3, 3)), 60_000))
        // Nothing was sent.
        assertEquals("NO_CONNECTION", actNow(Act.Resign, 16_000))
        assertEquals(0, fake.names().count { it == "game/resign" })
    }

    @Test
    fun saysWhyTheSiteRefuses() = world(2 to 2, 6 to 6) {
        fake.surprises["game/move"] = { fake.event("game/5/error", "Illegal ko") }
        assertEquals("MOVE_REFUSED", actNow(mine))
        fake.surprises["game/move"] = { fake.answer(it, null, JSONObject().put("message", "Self-capture")) }
        assertEquals("MOVE_REFUSED", actNow(mine))
        // Both answers can come late, after a good one.
        fake.surprises.clear()
        assertEquals("done", actNow(mine))
        event("error", "Late")
        fake.play(5, Point(8, 8))
        live.pass(100)
        assertEquals("done", actNow(Act.Move(4, null)))
        assertEquals("..", fake.last("game/move").getString("move"))
    }

    @Test
    fun takesMovesBack() = world(2 to 2, 6 to 6, 4 to 4) {
        assertEquals("done", actNow(Act.RequestUndo))
        assertEquals(3, fake.last("game/undo/request").getInt("move_number"))
        game.game!!.undo!!.run { assertEquals(listOf<Any>(3, true), listOf(moveNumber, isBlack)) }
        event("undo_accepted", 3)
        assertEquals(2, moves.size)
        assertNull(game.game!!.undo)

        // The opponent asks, and the user accepts or not.
        fake.play(5, Point(8, 8))
        fake.play(5, Point(7, 7))
        live.pass(100)
        event("undo_requested", JSONObject().put("move_number", 4).put("requested_by", 8).put("undo_move_count", 2))
        assertEquals(false, game.game!!.undo!!.isBlack)
        fake.surprises["game/undo/cancel"] = { fake.event("game/5/undo_canceled", 4) }
        assertEquals("done", actNow(Act.CancelUndo))
        assertEquals("MOVE_REFUSED", actNow(Act.AcceptUndo))
        event("undo_requested", JSONObject().put("move_number", 4).put("requested_by", 8).put("undo_move_count", 2))
        fake.surprises["game/undo/accept"] = { fake.event("game/5/undo_accepted", JSONObject().put("move_number", 4).put("undo_move_count", 2)) }
        val count = moves.size
        assertEquals("done", actNow(Act.AcceptUndo))
        assertEquals(count - 2, moves.size)

        // A move forgets the request; the old form does not say whose it is.
        event("undo_requested", moves.size)
        assertEquals(!game.game!!.isBlackToPlay, game.game!!.undo!!.isBlack)
        fake.games[5]!!.put("moves", JSONArray((0 until moves.size).map { JSONArray(listOf(it, 0, 1)) }))
        fake.play(5, Point(1, 1))
        live.pass(100)
        assertNull(game.game!!.undo)
        assertEquals("MOVE_REFUSED", actNow(Act.CancelUndo))
    }

    @Test
    fun countsTheGame() = world(2 to 2, 6 to 6, -1 to -1, -1 to -1) {
        event("phase", "stone removal")
        // As the site counts by itself.
        val score = """{"white": {"total": 40.5, "scoring_positions": "ggaa"}, "black": {"total": 30, "scoring_positions": "bb"}}"""
        event("removed_stones", JSONObject().put("removed", true).put("stones", "gg").put("all_removed", "gg").put("score", JSONObject(score)))
        game.game!!.run {
            assertEquals(REMOVAL, phase)
            assertEquals(setOf(Point(6, 6)), removed)
            assertEquals(listOf(30.0, 40.5), listOf(this.score!!.black, this.score.white))
            assertEquals(listOf(Point(6, 6), Point(0, 0)), this.score.whitePoints)
            assertFalse(isTurnOf(7) || isTurnOf(8))
        }
        event("removed_stones_accepted", JSONObject().put("player_id", 8).put("stones", "gg"))
        assertEquals(listOf(8L), game.game!!.acceptedBy.map { it.id })
        // Changing them cancels the agreement.
        assertEquals("done", actNow(Act.SetRemoved(setOf(Point(6, 6), Point(2, 2)), isRemoved = true)))
        assertEquals("ggcc", fake.last("game/removed_stones/set").getString("stones"))
        game.game!!.run {
            assertEquals(2, removed.size)
            assertEquals(0, acceptedBy.size)
            assertNull(this.score)
        }
        // Not what the user did not see.
        assertEquals("MOVE_REFUSED", actNow(Act.AcceptRemoved(setOf(Point(6, 6)))))
        assertEquals("done", actNow(Act.AcceptRemoved(setOf(Point(6, 6), Point(2, 2)))))
        assertEquals("ggcc", fake.last("game/removed_stones/accept").getString("stones"))
        // The old form, without all of them.
        event("removed_stones", JSONObject().put("removed", false).put("stones", "cc"))
        assertEquals(setOf(Point(6, 6)), game.game!!.removed)

        assertEquals("done", actNow(Act.RejectRemoved))
        assertEquals(0, game.game!!.removed.size)
        assertEquals("MOVE_REFUSED", actNow(Act.RejectRemoved))
        event("phase", "stone removal")
        event("phase", "finished")
        // How it ended comes with the whole game.
        fake.finish(5, "B+3.5", 7)
        live.pass(100)
        game.game!!.result!!.run {
            assertEquals(listOf<Any?>(true, "B+3.5", 1_770_000_000_000), listOf(isBlackWinner, outcome, endedAt))
        }
        assertNull(game.game!!.clock)
        assertEquals("MOVE_REFUSED", actNow(Act.Resign))
    }

    @Test
    fun endsTheGame() {
        world(2 to 2) {
            assertEquals("done", actNow(Act.Cancel))
            assertNull(game.game!!.result!!.isBlackWinner)
        }
        world(2 to 2, 3 to 3, 4 to 4, 5 to 5, 6 to 6, 7 to 7) {
            assertEquals("MOVE_REFUSED", actNow(Act.Cancel))
            assertEquals("done", actNow(Act.Resign))
            assertEquals(false, game.game!!.result!!.isBlackWinner)
        }
        // Leaving the game while something is waited for.
        world(2 to 2, 6 to 6) {
            fake.surprises["game/move"] = {}
            val result = act(mine)
            live.pass(100)
            game.stop()
            live.pass(100)
            assertEquals("NO_ANSWER", result.getCompleted())
            assertEquals("game/disconnect", fake.names().last())
        }
    }

    @Test
    fun aGuestOnlyWatches() = world(2 to 2, 6 to 6, isOpen = false) {
        fake.chats[5] = mutableListOf(chatLine("a", "Hi"))
        fake.userId = -9
        live.open()
        game.start()
        live.pass(100)
        assertTrue(game.isCurrent)
        assertEquals("LIVE_UNAVAILABLE", actNow(mine))
        assertEquals("LIVE_UNAVAILABLE", actNow(Act.Resign))
        assertEquals(0, fake.names().count { it == "game/move" })
    }

    /** A game of correspondence goes on without the socket. */
    private val hello = Act.Chat(" Hello! ", null)
    private fun World.countSent() = fake.names().count { it == "game/chat" }

    @Test
    fun writesInTheChat() = world(2 to 2, 6 to 6) {
        assertTrue(game.canChat)
        assertEquals(listOf(true), news.map { it.isWhole })
        val before = told.size
        assertEquals("done", actNow(hello))
        assertEquals("""{"game_id":5,"type":"main","move_number":2,"body":"Hello!"}""", fake.last("game/chat").toString())
        fake.write(5, chatLine("a", "Hi"))
        live.pass(100)
        assertEquals(listOf("main Me: Hello!", "main Ada: Hi"), shown)
        assertEquals(listOf(true, false, false), news.map { it.isWhole })
        // The game is not told again for a line.
        assertEquals(before, told.size)
        assertEquals("done", actNow(Act.Chat("Hello!", 1)))
        assertEquals(1, fake.last("game/chat").getInt("move_number"))
        for (text in listOf("", " \n\u202e ", "x".repeat(301))) assertEquals("CHAT_REFUSED", actNow(Act.Chat(text, null)))
        assertEquals(2, countSent())
        assertEquals("done", actNow(Act.Chat("x".repeat(300), null)))
    }

    @Test
    fun aLineIsSentOnce() = world(2 to 2, 6 to 6) {
        // The same words, from before, are not the answer.
        fake.write(5, chatLine("old", "Hello!", by = 7))
        // It arrives, but the connection falls.
        fake.surprises["game/chat"] = {
            fake.chats[5]!! += chatLine("new", "Hello!", by = 7)
            fake.drop()
        }
        val result = act(hello)
        live.pass(500)
        assertFalse(result.isCompleted)
        live.pass(2_000)
        assertEquals("done", result.getCompleted())
        assertEquals(listOf("main Me: Hello!", "main Me: Hello!"), shown)
        assertTrue(news.last().isWhole)

        // It is lost: no one knows, and it is not sent again.
        fake.surprises["game/chat"] = { fake.drop() }
        val lost = act(hello)
        live.pass(10_000)
        assertEquals("NO_ANSWER", lost.getCompleted())
        assertEquals(2, countSent())
        assertEquals(2, shown.size)

        // It arrives and nothing says so: the chat is asked again, on the same connection.
        val number = live.connection.number
        fake.surprises["game/chat"] = { fake.chats[5]!! += chatLine("quiet", "Hello!", by = 7) }
        val quiet = act(hello)
        live.pass(12_000)
        assertEquals("done", quiet.getCompleted())
        assertEquals(number, live.connection.number)
        assertEquals(3, countSent())
        assertEquals(3, shown.size)
    }

    @Test
    fun saysWhyALineIsRefused() = world(2 to 2, 6 to 6) {
        fake.surprises["game/chat"] = { fake.answer(it, null, JSONObject().put("message", "You cannot chat")) }
        assertEquals("CHAT_REFUSED", actNow(hello))
        fake.surprises["game/chat"] = { fake.event("game/5/error", "Muted") }
        assertEquals("CHAT_REFUSED", actNow(hello))
        assertEquals(emptyList<String>(), shown)
        // A move does not wait for a line.
        fake.surprises["game/chat"] = {}
        val slow = act(hello)
        live.pass(100)
        assertEquals("done", actNow(mine))
        assertFalse(slow.isCompleted)
        live.pass(12_000)
        assertEquals("NO_ANSWER", slow.getCompleted())
    }

    @Test
    fun theSiteTakesLinesAway() = world(2 to 2, 6 to 6) {
        for (id in listOf("a", "b", "c")) fake.write(5, chatLine(id, id))
        live.pass(100)
        event("chat/remove", JSONObject().put("game_id", 5).put("chat_ids", JSONArray(listOf("a", "unknown"))))
        assertEquals(listOf("a"), news.last().removed)
        assertEquals(listOf("main Ada: b", "main Ada: c"), shown)
        // The same line, corrected.
        event("chat", chatLine("b", "B"))
        assertEquals(listOf("main Ada: B", "main Ada: c"), shown)
        event("reset-chats", null)
        assertEquals(emptyList<String>(), shown)
        assertTrue(news.last().isWhole)
        val size = news.size
        for ((name, data) in listOf("chat" to null, "chat" to 5, "chat" to JSONObject(), "chat/remove" to null, "chat/remove" to 5)) event(name, data)
        assertEquals(size, news.size)
    }

    @Test
    fun aNewConnectionTellsTheChatAgain() = world(2 to 2, 6 to 6) {
        for (id in listOf("a", "b")) fake.write(5, chatLine(id, id))
        live.pass(100)
        fake.drop()
        // One went away and one came in the meantime.
        fake.chats[5]!!.run { removeAt(0); add(chatLine("c", "c")) }
        live.pass(2_000)
        assertEquals(listOf("main Ada: b", "main Ada: c"), shown)
        assertTrue(news.last().isWhole)
        game.tell()
        assertEquals(listOf("b", "c"), news.last().run { check(isWhole); lines.map { it.id } })
        // Only the last ones.
        for (number in 1..600) fake.event("game/5/chat", chatLine("$number", "$number"))
        live.pass(100)
        game.tell()
        assertEquals(500, news.last().lines.size)
        assertEquals("600", news.last().lines.last().id)
    }

    /** The site sends all of these to who plays, also what a program thinks of the game. */
    @Test
    fun hidesWhatIsNotForWhoPlays() = world(2 to 2, 6 to 6) {
        val analysis = JSONObject().put("type", "analysis").put("name", "Win rate: 90%").put("moves", "cn")
        fake.write(5, chatLine("1", "My plan", by = 7, channel = "malkovich"))
        fake.write(5, chatLine("2", "Their plan", channel = "malkovich"))
        fake.write(5, chatLine("3", analysis, channel = "malkovich"))
        fake.write(5, chatLine("4", "Black is ahead", by = 9, channel = "spectator"))
        fake.write(5, chatLine("5", "Secret", by = 9, channel = "hidden"))
        fake.write(5, chatLine("6", analysis))
        live.pass(100)
        assertEquals(listOf("malkovich Me: My plan", "other Ada: "), shown)
        fake.finish(5, "Resignation", 8)
        live.pass(100)
        assertEquals(
            listOf("malkovich Me: My plan", "malkovich Ada: Their plan", "main Zoe: Black is ahead", "other Ada: "), shown,
        )
    }

    @Test
    fun cleansTheLines() {
        fun text(body: Any?) = parseChatLine(chatLine("a", body))!!.text
        assertEquals("one two three", text(" one\ntwo\u0000\t\u2028three "))
        assertEquals("abc", text("a\u202eb\u2066c\u200f\ufeff"))
        assertEquals("\ud83d\udc68\u200d\ud83d\udc69", text("\ud83d\udc68\u200d\ud83d\udc69"))
        assertEquals("a".repeat(1000) + "…", text("a".repeat(5000)))
        assertEquals("a".repeat(999) + "…", text("a".repeat(999) + "\ud83d\udc68"))
        assertEquals("Good luck", text(JSONObject("""{"type": "translated", "en": "Good luck", "xx": "?"}""")))
        for (body in listOf(null, 5, JSONObject(), JSONArray(), JSONObject("""{"type": "review", "review_id": 3}"""))) {
            assertEquals("", text(body))
            assertEquals("other", parseChatLine(chatLine("a", body))!!.kind)
        }
        val line = parseChatLine(chatLine("a", "Hi").apply { getJSONObject("line").put("username", "A\u202eda").put("move_number", JSONObject.NULL) })!!
        assertEquals(Player(8, "Ada", 20), line.player)
        assertEquals(1_770_000_000_000, line.at)
        assertNull(line.moveNumber)
        assertNull(parseChatLine(JSONObject().put("line", JSONObject())))
    }

    @Test
    fun hasAReserve() = world(speed = "correspondence", isOpen = false) {
        val game = FakeAccountSite.FakeGame(5, "Ada", moves = mutableListOf(Point(2, 2), Point(6, 6))).also { site.games += it }
        fake.isReachable = false
        live.open()
        this.game.start()
        live.pass(100)
        assertEquals(2, moves.size)
        assertFalse(this.game.isCurrent)

        assertEquals("done", actNow(mine, 5_000))
        assertEquals("""{"move":"ee"}""", site.requests.last { it.method == "POST" }.body)
        assertEquals(3, moves.size)
        assertEquals("MOVE_REFUSED", actNow(Act.Move(3, null), 5_000))
        assertEquals("done", actNow(mine, 5_000))
        assertEquals(1, site.posts().size)
        assertEquals("NO_CONNECTION", actNow(Act.Resign, 16_000))

        // The answer is lost, before or after the site received it.
        game.moves += Point(7, 7)
        site.surprises["POST /api"] = {
            game.moves += Point(3, 3)
            throw OgsException(Problem.NO_ANSWER)
        }
        assertEquals("done", actNow(Act.Move(4, Point(3, 3)), 5_000))
        game.moves += Point(7, 8)
        site.surprises["POST /api"] = { throw OgsException(Problem.NO_ANSWER) }
        assertEquals("MOVE_NOT_RECEIVED", actNow(Act.Move(6, null), 5_000))
        site.surprises["POST /api"] = { throw site.error(400, "Illegal") }
        assertEquals("MOVE_REFUSED", actNow(Act.Move(6, null), 5_000))
        site.surprises["POST /api"] = { throw OgsException(Problem.NO_CONNECTION) }
        assertEquals("NO_CONNECTION", actNow(Act.Move(6, null), 5_000))
        site.surprises["POST /api"] = {
            site.surprises["GET /api"] = { throw OgsException(Problem.NO_CONNECTION) }
            throw OgsException(Problem.NO_ANSWER)
        }
        assertEquals("NO_ANSWER", actNow(Act.Move(6, null), 5_000))
        assertEquals(6, site.posts().size)
    }

    // Reading a game

    private fun parse(edit: JSONObject.() -> Unit) = parseOpenGame(gameData(5, at = 1_000_000).apply(edit))

    private fun JSONObject.clock(system: String, clock: String) {
        put("time_control", JSONObject("""{"speed": "live", $system}"""))
        put("clock", JSONObject("""{"current_player": 7, "last_move": 1000000, $clock}"""))
    }

    @Test
    fun understandsEveryClock() {
        // 100 seconds, then 3 periods of 20.
        val byoyomi = parse {
            clock(
                """"system": "byoyomi", "main_time": 100, "period_time": 20, "periods": 3""",
                """"expiration": 1160000, "black_time": {"thinking_time": 100, "periods": 3, "period_time": 20},
                "white_time": {"thinking_time": 0, "periods": 2, "period_time": 20}""",
            )
        }.clock!!
        assertEquals(1_000_000L, byoyomi.since)
        assertEquals(Side(70_000, 3, 20_000), byoyomi.at(1_030_000))
        assertEquals(Side(0, 3, 15_000), byoyomi.at(1_105_000))
        assertEquals(Side(0, 1, 1_000), byoyomi.at(1_159_000))
        assertEquals(Side(0, 0, 0), byoyomi.at(1_170_000))
        assertEquals(Side(0, 2, 20_000), byoyomi.white)

        val canadian = parse {
            clock(
                """"system": "canadian", "main_time": 100, "period_time": 60, "stones_per_period": 10""",
                """"expiration": 1055000, "black_time": {"thinking_time": 0, "moves_left": 4, "block_time": 55}, "white_time": {"thinking_time": 9.5}""",
            )
        }.clock!!
        assertEquals(Side(0, 0, 45_000, 4), canadian.at(1_010_000))
        assertEquals(9_500L, canadian.white.main)

        val fischer = parse { clock(""""system": "fischer", "time_increment": 5""", """"expiration": 1030000, "black_time": {"thinking_time": 30}, "white_time": {"thinking_time": 12}""") }
        assertEquals(Side(20_000), fischer.clock!!.at(1_010_000))
        assertEquals(12_000L, fischer.timeLeft(isBlack = false, now = 1_010_000))
        assertEquals(20_000L, fischer.timeLeft(isBlack = true, now = 1_010_000))

        val simple = parse { clock(""""system": "simple", "per_move": 60""", """"expiration": 1060000, "black_time": 60, "white_time": 60""") }.clock!!
        assertEquals(Side(50_000), simple.at(1_010_000))
        val none = parse { clock(""""system": "none"""", """"expiration": null, "black_time": null, "white_time": null""") }
        assertNull(none.timeLeft(isBlack = true, now = 1_010_000))
        assertEquals(Side(0), none.clock!!.at(1_010_000))
        // A strange one is not a reason to stop.
        assertEquals(Side(0), parse { clock(""""system": "byoyomi"""", """"expiration": 1000000, "black_time": {"periods": 3}""") }.clock!!.at(1_010_000))
    }

    @Test
    fun knowsWhenTheClockStandsStill() {
        val start = parse { getJSONObject("clock").put("start_mode", true).put("expiration", 1_030_000) }
        assertEquals(1_030_000L, start.clock!!.startsBy)
        assertEquals(300_000L, start.clock!!.at(1_020_000).main)
        assertEquals(10_000L, start.timeLeft(isBlack = true, now = 1_020_000))

        val paused = parse { put("paused_since", 1_020_000_000_000).put("pause_control", JSONObject().put("paused", JSONObject())).put("clock", getJSONObject("clock").put("last_move", 1_020_000_000_000 - 20_000).put("expiration", 1_020_000_000_000 + 430_000)) }
        assertTrue(paused.isPaused)
        assertEquals(280_000L, paused.clock!!.at(1_020_009_000_000).main)
        // The moment of the last pause stays also when it is over.
        assertFalse(parse { put("paused_since", 1_020_000).put("pause_control", JSONObject()) }.isPaused)
        assertTrue(parse { put("paused_since", 1_020_000) }.isPaused)

        // The events of a pause.
        val record = GameRecord(gameData(5, at = START))
        val clock = JSONObject("${record.data.getJSONObject("clock")}")
        assertTrue(record.apply("clock", clock.put("pause", JSONObject().put("paused", true).put("paused_since", START + 20_000).put("pause_control", JSONObject().put("paused", 1)))))
        assertEquals(280_000L, record.game.clock!!.at(START + 90_000).main)
        record.apply("clock", clock.put("expiration", START + 520_000).put("pause", JSONObject().put("paused", false)))
        assertFalse(record.game.isPaused)
        assertEquals(290_000L, record.game.clock!!.at(START + 80_000).main)
    }

    @Test
    fun knowsWhoPlayedEachMove() {
        fun colors(edit: JSONObject.() -> Unit) = parse(edit).colors.joinToString("") { if (it) "b" else "w" }
        val four = JSONArray((0 until 4).map { JSONArray(listOf(it, 0, 1)) })
        assertEquals("bwbw", colors { put("moves", four) })
        assertEquals("bbwb", colors { put("moves", four).put("handicap", 2).put("free_handicap_placement", true) })
        assertEquals("wbwb", colors { put("moves", four).put("handicap", 2).put("initial_player", "white") })
        // After a game that goes on after the count, the site says it.
        val said = JSONArray(listOf(JSONArray("[0,0,1]"), JSONArray("""[1,0,1,null,{"black_clock":{}}]"""), JSONArray("[2,0,1]")))
        assertEquals("bbw", colors { put("moves", said) })
        val setup = parse { put("initial_state", JSONObject().put("black", "aabb").put("white", "zz")) }
        assertEquals(listOf(listOf(Point(0, 0), Point(1, 1)), emptyList()), listOf(setup.blackSetup, setup.whiteSetup))
    }

    @Test
    fun strangeGamesAreErrors() {
        for (json in listOf("{}", """{"gamedata": null}""", """{"gamedata": {"clock": {}, "width": 99, "height": 9}}""")) {
            assertEquals(json, Problem.BAD_ANSWER, assertThrows(OgsException::class.java) { GameRecord(gameDataOf(JSONObject(json))) }.problem)
        }
    }
}
