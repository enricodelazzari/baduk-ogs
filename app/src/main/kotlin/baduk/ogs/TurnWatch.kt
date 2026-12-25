package baduk.ogs

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.core.content.edit
import org.json.JSONObject
import kotlin.concurrent.thread

private const val CHANNEL = "turns"
const val TURN_NOTIFICATION = 1
const val CHALLENGE_NOTIFICATION = 2
const val TURN_JOB = 1

private const val HALF_HOUR = 30 * 60 * 1000L
private const val THREE_HOURS = 3 * 60 * 60 * 1000L
private const val ONE_DAY = 24 * 60 * 60 * 1000L

/** The games that Baduk is showing: there is nothing to tell. */
@Volatile
var watchedGames = emptySet<Long>()

/** What is written here changes both from Baduk and from the job. */
private val writing = Any()

/**
 * Tells the user when it is their turn and when somebody challenges them, if they want. It remembers the received
 * challenges that the user knows of and, for each game in progress:
 * - "told": the number of moves at the last turn of the user they know of, from a notification or from Baduk;
 * - "isMine": whether it was their turn, and "readAt": when;
 * - "isShown": whether it is in the notification, with "opponent" and, if there is a limit, "endsAt" for its text.
 */
class TurnWatch(private val context: Context) {

    private val settings = context.getSharedPreferences("turns", Context.MODE_PRIVATE)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val jobs = context.getSystemService(JobScheduler::class.java)

    val isOn get() = settings.getBoolean("isOn", false)

    /** In the settings of the phone: all the notifications, or this kind. */
    val isBlocked
        get() = !notifications.areNotificationsEnabled() ||
            notifications.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE

    fun turnOn() {
        createChannel()
        settings.edit(commit = true) { putBoolean("isOn", true) }
        schedule(isSignedIn = true)
    }

    /** Also forgets the games. */
    fun turnOff() {
        synchronized(writing) { settings.edit(commit = true) { clear() } }
        schedule(isSignedIn = false)
        notifications.cancel(TURN_NOTIFICATION)
        notifications.cancel(CHALLENGE_NOTIFICATION)
    }

    /** Scheduling again would make the half hour start again. */
    fun schedule(isSignedIn: Boolean) {
        if (!isOn || !isSignedIn) return jobs.cancel(TURN_JOB)
        if (jobs.getPendingJob(TURN_JOB) != null) return
        jobs.schedule(
            JobInfo.Builder(TURN_JOB, ComponentName(context, TurnJob::class.java))
                .setPeriodic(HALF_HOUR)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build(),
        )
    }

    /** The user sees these [games] in Baduk; [isAll] when they are all those in progress. */
    fun seen(games: List<OpenGame>, player: Player, isAll: Boolean) {
        if (!isOn) return
        synchronized(writing) {
            val known = load()
            if (isAll) known.keys.retainAll(games.map { it.id }.toSet())
            for (game in games) {
                known[game.id] = entry(game, player, known[game.id]).put("isShown", false)
                    .apply { if (game.isTurnOf(player.id)) put("told", game.moves.size) }
            }
            save(known)
            show(known, isNew = false)
        }
    }

    /** The user sees in Baduk all the [received] challenges. */
    fun seenChallenges(received: List<Challenge>) {
        if (!isOn) return
        synchronized(writing) {
            saveChallenges(received)
            notifications.cancel(CHALLENGE_NOTIFICATION)
        }
    }

    private fun saveChallenges(received: List<Challenge>) =
        settings.edit(commit = true) { putStringSet("challenges", received.map { "${it.id}" }.toSet()) }

    /** Asks the site and tells what is new. Waits for the answers. */
    fun check(isStopped: () -> Boolean = { false }) {
        if (!isOn || isBlocked) return
        val account = Account(context)
        val read = mutableListOf<OpenGame>()
        var inProgress: Set<Long>? = null
        var received: List<Challenge>? = null
        val player = try {
            account.me().also { player ->
                val ids = account.gamesInProgress(player, withLive = false)
                inProgress = ids.toSet()
                val known = synchronized(writing) { load() }
                var isAnswering = true
                for (id in ids) {
                    if (isStopped()) break
                    if (!isWorthReading(known[id])) continue
                    try {
                        read += account.game(id).game
                    } catch (e: OgsException) {
                        // One game that cannot be read does not hide the others.
                        if (e.problem == Problem.BAD_ANSWER && e.code < 500) continue
                        if (e.problem == Problem.SIGNED_OUT) throw e
                        // The others wait for the next time.
                        isAnswering = false
                        break
                    }
                }
                if (isAnswering && !isStopped()) {
                    try {
                        received = account.directChallenges().filter { it.isFor(player) && it.terms?.isLive == false }
                    } catch (e: OgsException) {
                        if (e.problem == Problem.SIGNED_OUT) throw e
                    }
                }
            }
        } catch (e: OgsException) {
            if (e.problem == Problem.SIGNED_OUT) askToSignIn()
            return
        }
        synchronized(writing) {
            // In the meantime the user may have changed their mind.
            if (!isOn) return
            val known = load()
            inProgress?.let(known.keys::retainAll)
            var isNew = false
            for (game in read) {
                val old = known[game.id]
                val entry = entry(game, player, old)
                val isMine = game.isTurnOf(player.id)
                if (!isMine) {
                    entry.put("isShown", false)
                } else if (game.id in watchedGames) {
                    entry.put("told", game.moves.size).put("isShown", false)
                } else if (game.moves.size > (old?.optInt("told", -1) ?: -1)) {
                    entry.put("told", game.moves.size).put("isShown", true)
                    isNew = true
                }
                known[game.id] = entry
            }
            save(known)
            show(known, isNew)
            received?.let(::tellChallenges)
        }
    }

    /** Each challenge once. */
    private fun tellChallenges(received: List<Challenge>) {
        val told = settings.getStringSet("challenges", null).orEmpty()
        saveChallenges(received)
        if (received.isEmpty()) return notifications.cancel(CHALLENGE_NOTIFICATION)
        if (received.all { "${it.id}" in told }) return
        val single = received.singleOrNull()
        val title = if (single != null) context.getString(R.string.challenge_from, single.challenger.name)
        else context.getString(R.string.challenges_count, received.size)
        val text = if (single != null) single.terms?.run {
            "$width×$height · ${context.getString(if (isRanked) R.string.ranked else R.string.friendly)}"
        } else received.joinToString { it.challenger.name }
        notify(CHALLENGE_NOTIFICATION, title, text, 0, isNew = true)
    }

    /**
     * The turn changes by itself only where the opponent has to move. The games in the notification are read to know
     * if the user played on the site; the others where it is their turn too, for the same reason, but less often.
     */
    private fun isWorthReading(known: JSONObject?) = known == null || !known.optBoolean("isMine") || known.optBoolean("isShown") ||
        System.currentTimeMillis() - known.optLong("readAt") !in 0 until THREE_HOURS

    private fun entry(game: OpenGame, player: Player, old: JSONObject?): JSONObject {
        val now = System.currentTimeMillis()
        val left = if (game.isPaused) null else game.timeLeft(game.isBlackToPlay, now)
        return JSONObject()
            .put("told", old?.optInt("told", -1) ?: -1)
            .put("isShown", old?.optBoolean("isShown") ?: false)
            .put("isMine", game.isTurnOf(player.id))
            .put("readAt", now)
            .put("opponent", game.opponentOf(player.id).name)
            .put("endsAt", left?.let { now + it })
    }

    /** What the user swiped away, or was lost restarting the phone, is not shown again. */
    private fun load(): MutableMap<Long, JSONObject> {
        val json = JSONObject(settings.getString("games", null) ?: "{}")
        val isThere = notifications.activeNotifications.any { it.id == TURN_NOTIFICATION }
        return json.keys().asSequence().associateTo(mutableMapOf()) { id ->
            id.toLong() to json.getJSONObject(id).apply { if (!isThere) put("isShown", false) }
        }
    }

    private fun save(known: Map<Long, JSONObject>) =
        settings.edit(commit = true) { putString("games", JSONObject(known.mapKeys { "${it.key}" }).toString()) }

    /** One notification for all the games; only something new makes a sound. */
    private fun show(known: Map<Long, JSONObject>, isNew: Boolean) {
        val shown = known.filterValues { it.optBoolean("isShown") }
        if (shown.isEmpty()) return notifications.cancel(TURN_NOTIFICATION)
        val resources = context.resources
        fun timeLeft(game: JSONObject): String? {
            val left = game.optLong("endsAt", Long.MAX_VALUE) - System.currentTimeMillis()
            return if (left < ONE_DAY) resources.duration(left.coerceAtLeast(0)) else null
        }
        val single = shown.values.singleOrNull()
        val title: String
        val text: String?
        if (single != null) {
            title = context.getString(R.string.turn_against, single.text("opponent"))
            text = timeLeft(single)?.let { context.getString(R.string.time_left, it) }
        } else {
            title = context.getString(R.string.turn_in_games, shown.size)
            text = shown.values.joinToString { game -> game.text("opponent") + timeLeft(game)?.let { " ($it)" }.orEmpty() }
        }
        notify(TURN_NOTIFICATION, title, text, if (single != null) shown.keys.single() else 0, isNew)
    }

    private fun askToSignIn() {
        // Not after signing out, which also turns this off.
        if (!isOn) return
        schedule(isSignedIn = false)
        notify(TURN_NOTIFICATION, context.getString(R.string.turns_stopped), context.getString(R.string.signed_out), 0, isNew = true)
    }

    private fun notify(id: Int, title: String, text: String?, gameId: Long, isNew: Boolean) {
        createChannel()
        // The games are there. To sign in again, or without it, this app.
        val open = (if (Account(context).isSignedIn) openBaduk(context, gameId) else null) ?: openMain(context)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_turn)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(context, id, open, flags))
            .setAutoCancel(true)
            .setOnlyAlertOnce(!isNew)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .build()
        notifications.notify(id, notification)
    }

    /** If it is already there only its name changes, with the language. */
    private fun createChannel() = notifications.createNotificationChannel(
        NotificationChannel(CHANNEL, context.getString(R.string.turns_and_challenges), NotificationManager.IMPORTANCE_DEFAULT),
    )
}

/** Whether the main app is there, and can use this one: the older ones cannot play. */
enum class Baduk { MISSING, OLD, READY }

private const val BADUK = "io.github.enricodelazzari.baduk"

fun findBaduk(context: Context): Baduk {
    if (context.packageManager.getLaunchIntentForPackage(BADUK) == null) return Baduk.MISSING
    val info = context.packageManager.getApplicationInfo(BADUK, PackageManager.GET_META_DATA)
    return if ((info.metaData?.getInt("baduk.ogs.link") ?: 0) > 0) Baduk.READY else Baduk.OLD
}

/** What opens Baduk at a game, or at the page of OGS if it is 0; null when Baduk is not [Baduk.READY]. */
fun openBaduk(context: Context, gameId: Long): Intent? =
    if (findBaduk(context) != Baduk.READY) null
    else context.packageManager.getLaunchIntentForPackage(BADUK)?.addFlags(BACK_TO_TOP)?.putExtra("ogsGameId", gameId)

/** With NEW_TASK alone an app that is already open would not receive the intent. */
private const val BACK_TO_TOP = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

/** Opens the main screen, or goes back to it, as the icon of the app does. */
fun openMain(context: Context): Intent =
    Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .addFlags(BACK_TO_TOP)

/** Android starts it about every half hour, when there is a network, also after a restart of the phone. */
class TurnJob : JobService() {

    @Volatile
    private var isStopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        isStopped = false
        thread {
            try {
                TurnWatch(this).check { isStopped }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    /** In any case it starts again at the next period. */
    override fun onStopJob(params: JobParameters): Boolean {
        isStopped = true
        return false
    }
}

/** The two largest units, as "3 days, 4 hr". */
fun Resources.duration(millis: Long): String {
    val minutes = millis / 60_000
    val (days, hours) = minutes / (24 * 60) to minutes / 60 % 24
    val measures = when {
        days > 0 -> listOf(Measure(days, MeasureUnit.DAY), Measure(hours, MeasureUnit.HOUR))
        hours > 0 -> listOf(Measure(hours, MeasureUnit.HOUR), Measure(minutes % 60, MeasureUnit.MINUTE))
        else -> listOf(Measure(minutes, MeasureUnit.MINUTE))
    }
    return MeasureFormat.getInstance(configuration.locales[0], MeasureFormat.FormatWidth.SHORT).formatMeasures(*measures.toTypedArray())
}
