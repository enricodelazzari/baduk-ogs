package baduk.ogs

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import baduk.ogs.FakeAccountSite.FakeChallenge
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What goes to the site, and how what comes from it is understood. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChallengesTest {

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val me = Player(7, "Me")

    private fun open(edit: JSONObject.() -> Unit = {}) = parseChallenge(FakeChallenge(1, "Ada", edit = edit).json(), isDirect = false)

    /** These fields are known to work; without some of them the site answers 500. */
    @Test
    fun writesEverythingTheSiteNeeds() {
        val expected = """{"initialized":false,"min_ranking":-1000,"max_ranking":1000,"challenger_color":"automatic","aga_ranked":false,
            "game":{"name":"Friendly match","rules":"japanese","ranked":false,"width":19,"height":19,"handicap":0,"komi_auto":"automatic",
            "komi":null,"disable_analysis":false,"initial_state":null,"private":false,"time_control":"fischer",
            "time_control_parameters":{"system":"fischer","time_control":"fischer","speed":"correspondence","initial_time":259200,
            "time_increment":86400,"max_time":604800,"pause_on_weekends":true},"pause_on_weekends":true}}"""
        assertEquals(asMap(JSONObject(expected)), asMap(NewGame().json()))
    }

    private fun asMap(json: JSONObject): Map<String, Any> =
        json.keys().asSequence().associateWith { name -> json.get(name).let { if (it is JSONObject) asMap(it) else it } }

    @Test
    fun writesTheChoices() {
        val ranked = NewGame(size = 9, days = 7, isRanked = true, color = "black", rules = "chinese").json()
        // OGS decides these in a ranked game.
        assertEquals("automatic", ranked.getString("challenger_color"))
        val game = ranked.getJSONObject("game")
        assertEquals(-1, game.getInt("handicap"))
        assertEquals(listOf<Any>(9, 9, "chinese", true), listOf("width", "height", "rules", "ranked").map(game::get))
        val time = game.getJSONObject("time_control_parameters")
        assertEquals(listOf(21, 7, 28), listOf("initial_time", "time_increment", "max_time").map { time.getInt(it) / 86_400 })
        assertEquals("black", NewGame(color = "black").json().getString("challenger_color"))
    }

    @Test
    fun readsAChallenge() {
        val challenge = open { put("komi", "6.5").put("handicap", 2).put("private", true) }!!
        val terms = challenge.terms!!
        assertEquals("open-1", challenge.key)
        assertEquals(1001L, challenge.gameId)
        assertEquals(20, challenge.challengerRank)
        assertEquals(6.5, terms.komi!!, 0.0)
        assertEquals(2, terms.handicap)
        assertTrue(terms.isPrivate && terms.isPausedOnWeekends && !terms.isAnalysisDisabled && !terms.isRanked)
        assertNull(open()!!.terms!!.komi)
        assertNull(open { put("handicap", -1) }!!.terms!!.handicap)
        // An object is as good as a text.
        assertNotNull(open { put("time_control_parameters", JSONObject(getString("time_control_parameters"))) }!!.terms)
    }

    @Test
    fun leavesOutWhatItCannotPlay() {
        assertNull(open { put("rengo", true) })
        assertNull(open { put("time_control_parameters", """{"system": "fischer", "speed": "blitz", "time_increment": 5}""") })
        assertNull(parseChallenge(JSONObject(), isDirect = false))
        for (edit in listOf<JSONObject.() -> Unit>(
            { remove("time_control_parameters") }, { put("time_control_parameters", "?") }, { put("time_control_parameters", JSONObject.NULL) },
            { put("time_control_parameters", """{"system": "hourglass", "speed": "correspondence"}""") },
            { put("time_control_parameters", """{"system": "fischer", "speed": "correspondence", "time_increment": "x"}""") },
            { put("width", 99) }, { remove("height") }, { put("width", JSONArray()) },
        )) {
            val challenge = open(edit)!!
            assertNull(challenge.terms)
            assertFalse(challenge.isOpenTo(me, null))
        }
    }

    /** The documentation says that the nested objects are texts. */
    @Test
    fun understandsOnlyNumbersAndNames() {
        val numbers = parseChallenge(JSONObject("""{"id": 5, "challenger": 7, "challenged": "8", "game": 33}"""), isDirect = true)!!
        assertTrue(numbers.isFrom(me))
        assertEquals(8L, numbers.challenged!!.id)
        assertEquals(33L, numbers.gameId)
        assertNull(numbers.terms)
        val names = parseChallenge(JSONObject("""{"id": 5, "challenger": "me", "challenged": "Ada", "game": "x"}"""), isDirect = true)!!
        assertTrue(names.isFrom(me))
        assertEquals(Player(0, "Ada"), names.challenged)
        val nothing = parseChallenge(JSONObject("""{"id": 5, "challenger": null, "game": null, "challenger_color": null}"""), isDirect = true)!!
        assertFalse(nothing.isFrom(me) || nothing.isFor(me))
    }

    @Test
    fun knowsWhoCanAccept() {
        fun challenge(ranks: IntRange, isRanked: Boolean = false) =
            parseChallenge(FakeChallenge(1, "Ada", ranks = ranks, edit = { put("ranked", isRanked) }).json(), isDirect = false)!!
        assertTrue(challenge(20..25).isOpenTo(me, 20))
        assertTrue(challenge(20..25).isOpenTo(me, 25))
        assertFalse(challenge(20..25).isOpenTo(me, 19))
        assertFalse(challenge(20..25).isOpenTo(me, 26))
        assertTrue(challenge(20..25).isOpenTo(me, null))
        // Ada is 20.
        assertTrue(challenge(-1000..1000, isRanked = true).isOpenTo(me, 11))
        assertFalse(challenge(-1000..1000, isRanked = true).isOpenTo(me, 10))
        assertTrue(challenge(-1000..1000).isOpenTo(me, 1))
        assertFalse(parseChallenge(FakeChallenge(1, "Me").json(), isDirect = false)!!.isOpenTo(me, null))
    }

    @Test
    fun knowsTheColors() {
        fun isBlack(challenger: String, color: String) =
            parseChallenge(FakeChallenge(1, challenger, color = color).json(), isDirect = false)!!.isBlack(me)
        assertEquals(listOf(true, false, null), listOf("black", "white", "automatic").map { isBlack("Me", it) })
        assertEquals(listOf(false, true, null), listOf("black", "white", "strange").map { isBlack("Ada", it) })
    }

    @Test
    fun saysTheRanks() {
        assertEquals(listOf("30 kyu", "1 kyu", "1 dan", "9 dan"), listOf(0, 29, 30, 45).map(context.resources::rank))
        assertEquals(18, parseRank(JSONObject("""{"ranking": 18.97, "ratings": {"overall": {"deviation": 62.8}}}""")))
        assertNull(parseRank(JSONObject("""{"ranking": 18.97, "ratings": {"overall": {"deviation": 350}}}""")))
        assertNull(parseRank(JSONObject("""{"ranking": null}""")))
    }

    @Test
    fun saysHowTheClockWorks() {
        val day = 86_400L
        fun text(time: TimeRule) = context.resources.timeText(time)
        assertEquals("3 days at the start, each move adds 1 day, at most 7 days", text(TimeRule("fischer", 3 * day, day, 7 * day)))
        assertEquals("3 days at the start, each move adds 1 day, 12 hours", text(TimeRule("fischer", 3 * day, day * 3 / 2)))
        assertEquals("1 day, then byo-yomi: 5 × 12 hours", text(TimeRule("byoyomi", day, day / 2, count = 5)))
        assertEquals("1 day, then 2 days for every 10 moves", text(TimeRule("canadian", day, 2 * day, count = 10)))
        assertEquals("2 days for each move", text(TimeRule("simple", step = 2 * day)))
        assertEquals("28 days for the whole game", text(TimeRule("absolute", 28 * day)))
        assertEquals("No time limit", text(TimeRule("none")))
        RuntimeEnvironment.setQualifiers("it")
        assertEquals(
            "3 giorni all'inizio, ogni mossa aggiunge 1 giorno, al massimo 7 giorni",
            context.resources.timeText(TimeRule("fischer", 3 * day, day, 7 * day)),
        )
    }

    /** With the numbers of challenges that were really open on OGS. */
    @Test
    fun understandsEveryClockOfOgs() {
        val clocks = mapOf(
            """"system": "simple", "per_move": 43200""" to "12 hours for each move",
            """"system": "fischer", "initial_time": 259200, "max_time": 604800, "time_increment": 86400""" to
                "3 days at the start, each move adds 1 day, at most 7 days",
            """"system": "byoyomi", "main_time": 604800, "period_time": 86400, "periods": 5""" to "7 days, then byo-yomi: 5 × 1 day",
            """"system": "canadian", "main_time": 259200, "period_time": 432000, "stones_per_period": 10""" to
                "3 days, then 5 days for every 10 moves",
            """"system": "none"""" to "No time limit",
        )
        for ((clock, words) in clocks) {
            val terms = open {
                put("time_control_parameters", """{"speed": "correspondence", "pause_on_weekends": true, $clock}""")
                put("width", 17).put("height", 17).put("rules", "nz").put("handicap", -1)
            }!!.terms!!
            assertEquals(words, context.resources.timeText(terms.time))
        }
    }

    @Test
    fun readsOnlySomePages() {
        val site = FakeAccountSite()
        site.signIn(context)
        val answer = send
        send = { request ->
            val _ = answer(request)
            JSONObject().put("next", "https://example.com/").put("results", JSONArray(listOf(FakeChallenge(3, "Ada").json()))).toString().toByteArray()
        }
        assertEquals(listOf(3L), Account(context).openChallenges(me, null).map { it.id })
        assertEquals(5, site.asked().size)
    }
}
