package baduk.ogs

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** What went wrong, with the technical [details], which are not translated. */
class Failure(@param:StringRes val message: Int, val details: String?) {
    constructor(e: OgsException) : this(e.problem.message, e.details)
}

/** The tests put an invented site here. */
@VisibleForTesting
var ogs = Ogs()

class PickViewModel(application: Application, private val savedState: SavedStateHandle) : AndroidViewModel(application) {

    private val settings = application.getSharedPreferences("player", Context.MODE_PRIVATE)
    private val files = SgfFiles(application)

    /** OGS is a free service: one request at a time. */
    private val oneAtATime = Mutex()

    /** Whose games these are, or null the first time. */
    var player by mutableStateOf(settings.getString("name", null)?.let { Player(settings.getLong("id", 0), it) })
        private set
    var isChangingPlayer by mutableStateOf(false)
        private set
    var isSearching by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<Failure?>(null)
        private set
    private var search: Job? = null

    var games by mutableStateOf(emptyList<Game>())
        private set

    /** How many pages of the list are here. */
    var pages by mutableIntStateOf(0)
        private set
    var hasMore by mutableStateOf(true)
        private set
    var listError by mutableStateOf<Failure?>(null)
        private set
    private var loading: Job? = null

    /**
     * The chosen games, with when they ended. They are kept even if Android closes the app, and then
     * they can be imported before their page of the list is loaded again.
     */
    var chosen by mutableStateOf(
        savedState.get<LongArray>("chosen").orEmpty().zip(savedState.get<LongArray>("chosenEndedAt").orEmpty()).toMap(),
    )
        private set

    /** How many of the chosen games are ready, or null when not importing. */
    var progress by mutableStateOf<Int?>(null)
        private set
    var importError by mutableStateOf<Failure?>(null)
        private set

    /** For Baduk, once every chosen game is ready. */
    var answer by mutableStateOf<Intent?>(null)
        private set

    fun forgetOldFiles() = files.clear()

    fun changePlayer() {
        isChangingPlayer = true
    }

    fun keepPlayer() {
        search?.cancel()
        isSearching = false
        searchError = null
        isChangingPlayer = false
    }

    fun findPlayer(name: String) {
        if (isSearching || name.isBlank()) return
        isSearching = true
        searchError = null
        search = viewModelScope.launch {
            try {
                show(request { ogs.findPlayer(name.trim()) })
            } catch (e: OgsException) {
                searchError = Failure(e)
            }
            isSearching = false
        }
    }

    private fun show(found: Player) {
        settings.edit { putLong("id", found.id).putString("name", found.name) }
        if (found.id != player?.id) {
            loading?.cancel()
            loading = null
            games = emptyList()
            pages = 0
            hasMore = true
            listError = null
            importError = null
            choose(emptyMap())
        }
        player = found
        isChangingPlayer = false
    }

    /** Loads the next page, unless the last attempt failed: then only [retry] does. */
    fun loadMore() {
        val player = player ?: return
        // A very quick answer can come even before the job is stored: then it is already finished.
        if (loading?.isActive == true || !hasMore || listError != null) return
        loading = viewModelScope.launch {
            try {
                val page = request { ogs.games(player, pages + 1) }
                // A game that ended in the meantime moves the others to the next page.
                games = (games + page.games).distinctBy { it.id }
                hasMore = page.hasNext
                loading = null
                pages++
            } catch (e: OgsException) {
                listError = Failure(e)
                loading = null
            }
        }
    }

    fun retry() {
        listError = null
        loadMore()
    }

    fun toggle(game: Game) {
        if (progress != null) return
        importError = null
        choose(if (game.id in chosen) chosen - game.id else chosen + (game.id to game.endedAt))
    }

    private fun choose(games: Map<Long, Long>) {
        chosen = games
        savedState["chosen"] = games.keys.toLongArray()
        savedState["chosenEndedAt"] = games.values.toLongArray()
    }

    /** Downloads the chosen games that are not here yet, the latest first, and prepares the [answer]. */
    fun importGames() {
        if (progress != null || chosen.isEmpty()) return
        progress = 0
        importError = null
        val chosen = chosen.toList().sortedByDescending { (_, endedAt) -> endedAt }
        viewModelScope.launch {
            var current = 0L
            try {
                chosen.forEachIndexed { index, (id, _) ->
                    current = id
                    request { if (!files.has(id)) files.save(id, ogs.sgf(id)) }
                    progress = index + 1
                }
                answer = files.answer(chosen)
            } catch (e: OgsException) {
                val opponent = games.find { it.id == current }?.opponent
                importError = Failure(e.problem.message, listOfNotNull(opponent, e.details).joinToString(" · "))
                progress = null
            } catch (e: IOException) {
                importError = Failure(R.string.cannot_save, e.message)
                progress = null
            }
        }
    }

    private suspend fun <T> request(block: () -> T): T = oneAtATime.withLock { withContext(Dispatchers.IO) { block() } }
}

private fun LongArray?.orEmpty(): List<Long> = this?.toList() ?: emptyList()
