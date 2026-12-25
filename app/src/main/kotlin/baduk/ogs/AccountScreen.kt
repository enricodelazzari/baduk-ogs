package baduk.ogs

import android.Manifest
import android.content.Intent
import android.content.res.Resources
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.NumberFormat

/** What the user sees opening the app; the [links] are at the end of the first screen. */
@Composable
fun AccountScreen(model: AccountViewModel, onOpenPage: (Uri) -> Unit, links: @Composable () -> Unit) {
    val openId = model.openId
    when {
        !model.isSignedIn -> SignInScreen(model, onOpenPage, links)
        openId == null -> when (model.page) {
            Page.GAMES -> GamesScreen(model, onOpenPage, links)
            Page.NEW_GAME -> NewGameScreen(model, onOpenPage)
            Page.OPEN_CHALLENGES -> OpenChallengesScreen(model, onOpenPage)
        }
        else -> GameScreen(model) { onOpenPage(Uri.parse("$SITE/game/$openId")) }
    }
}

@Composable
private fun SignInScreen(model: AccountViewModel, onOpenPage: (Uri) -> Unit, links: @Composable () -> Unit) =
    Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState())) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.displaySmall)
            Text(stringResource(R.string.sign_in_details))
            model.error?.let { ErrorBand(it) }
            val canSignIn = clientId.isNotEmpty()
            Button(
                { model.startSignIn()?.let(onOpenPage) },
                Modifier.fillMaxWidth().heightIn(min = 56.dp),
                enabled = canSignIn && !model.isLoading,
            ) { Text(stringResource(if (model.isLoading) R.string.signing_in else R.string.sign_in)) }
            if (!canSignIn) Text(stringResource(R.string.cannot_sign_in))
        }
        HorizontalDivider()
        links()
    }

@Composable
fun ReloadButton(model: AccountViewModel) =
    IconButton(model::reload, enabled = !model.isLoading && !model.isSending) {
        Icon(painterResource(R.drawable.ic_reload), stringResource(R.string.reload))
    }

@Composable
fun Loading() {
    val loading = stringResource(R.string.loading)
    Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) {
        CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GamesScreen(model: AccountViewModel, onOpenPage: (Uri) -> Unit, links: @Composable () -> Unit) = Scaffold(
    topBar = { TopBar(model.player?.name ?: stringResource(R.string.app_name), null) { ReloadButton(model) } },
    bottomBar = { BeginBar(model) },
) { padding ->
    Column(Modifier.padding(padding)) {
        Notice(model, onOpenPage)
        PullToRefreshBox(model.isLoading && model.games != null, model::reload, Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize()) {
                val games = model.games
                val player = model.player
                if (games != null && player != null) {
                    val waiting = model.waiting.orEmpty()
                    if (games.isEmpty() && waiting.isEmpty() && model.received.isEmpty()) item { HowToBegin() }
                    title(R.string.challenges_received, model.received)
                    items(model.received, key = { it.key }) { ChallengeRow(it, player, model) }
                    val (playing, counting) = games.partition { it.phase == "play" }
                    val (mine, others) = playing.partition { it.isTurnOf(player.id) }
                    section(R.string.your_turn, mine, model, player)
                    section(R.string.not_your_turn, others, model, player)
                    section(R.string.stone_removal, counting, model, player)
                    title(R.string.waiting, waiting)
                    items(waiting, key = { it.key }) { WaitingRow(it, player, model) }
                } else if (model.isLoading) {
                    item { Loading() }
                }
                item {
                    WatchSwitch(model)
                    HorizontalDivider()
                    links()
                    HorizontalDivider()
                    OutlineButton(R.string.sign_out, Modifier.fillMaxWidth().padding(16.dp), onClick = model::signOut)
                }
            }
        }
    }
    ChallengeSheet(model)
}

@Composable
private fun HowToBegin() = Column(Modifier.padding(16.dp), Arrangement.spacedBy(10.dp)) {
    Text(stringResource(R.string.no_current_games), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.how_to_begin))
}

@Composable
private fun WatchSwitch(model: AccountViewModel) = Column {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { model.watchTurns(true) }
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(model.isWatching, role = Role.Switch) { isWanted ->
                // Android asks the user only if they have not decided yet.
                if (isWanted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    model.watchTurns(isWanted)
                }
            }
            .padding(16.dp, 14.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.tell_me), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.tell_me_details),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Switch(model.isWatching, onCheckedChange = null)
    }
    if (model.isWatchBlocked) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.notifications_blocked))
            OutlineButton(R.string.open_settings, Modifier.fillMaxWidth()) {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
        }
    }
}

/** Nothing if there is nothing [below] it. */
private fun LazyListScope.title(@StringRes title: Int, below: List<Any>) {
    if (below.isEmpty()) return
    item {
        Text(
            stringResource(title),
            Modifier.padding(16.dp, 14.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

private fun LazyListScope.section(@StringRes title: Int, games: List<OpenGame>, model: AccountViewModel, player: Player) {
    title(title, games)
    items(games, key = { it.id }) {
        GameRow(it, player, model.now) { model.open(it.id) }
        HorizontalDivider()
    }
}

@Composable
private fun GameRow(game: OpenGame, player: Player, now: Long, onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onOpen).heightIn(min = 72.dp).padding(16.dp, 10.dp),
    Arrangement.spacedBy(14.dp),
    Alignment.CenterVertically,
) {
    val isBlack = game.black.id == player.id
    StoneMark(isBlack, stringResource(if (isBlack) R.string.you_play_black else R.string.you_play_white))
    Column(Modifier.weight(1f)) {
        Text(
            game.opponentOf(player.id).name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleMedium,
        )
        val time = if (game.phase == "play") timeText(game, game.isBlackToPlay, now) else null
        Text(
            listOfNotNull("${game.width}×${game.height}", time).joinToString(" · "),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    Icon(painterResource(R.drawable.ic_next), null)
}

@Composable
private fun timeText(game: OpenGame, isBlack: Boolean, now: Long): String {
    val left = game.timeLeft(isBlack, now) ?: return stringResource(R.string.no_time_limit)
    val time = stringResource(R.string.time_left, LocalResources.current.duration(left))
    return if (game.isPaused) "$time (${stringResource(R.string.paused)})" else time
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

@Composable
private fun GameScreen(model: AccountViewModel, onOpenSite: () -> Unit) {
    BackHandler(onBack = model::close)
    val game = model.game
    val player = model.player
    Scaffold(
        topBar = {
            TopBar(
                if (game != null && player != null) game.opponentOf(player.id).name else stringResource(R.string.app_name),
                model::close,
            ) { ReloadButton(model) }
        },
    ) { padding ->
        if (game == null || player == null) {
            Column(Modifier.padding(padding)) {
                val error = model.error
                if (error == null) Loading() else {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
                        ErrorBand(error)
                        OutlineButton(R.string.retry, Modifier.fillMaxWidth(), onClick = model::reload)
                        OutlineButton(R.string.open_on_site, Modifier.fillMaxWidth(), onClick = onOpenSite)
                    }
                }
            }
            return@Scaffold
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val height = maxHeight
            if (maxWidth > height) {
                Row {
                    Board(model, game, Modifier.widthIn(max = height * game.width / game.height).align(Alignment.CenterVertically))
                    Column(Modifier.weight(1f)) {
                        Details(model, game, onOpenSite, Modifier.weight(1f)) { Players(game, model) }
                        MoveBar(model, game, player)
                    }
                }
            } else {
                // The board is never higher than what leaves room for the rest.
                val rest = if (model.error == null) 220.dp else 300.dp
                val boardWidth = (height - rest).coerceAtLeast(160.dp) * game.width / game.height
                Column {
                    Players(game, model)
                    Board(model, game, Modifier.widthIn(max = boardWidth).align(Alignment.CenterHorizontally))
                    Details(model, game, onOpenSite, Modifier.weight(1f)) {}
                    MoveBar(model, game, player)
                }
            }
        }
    }
}

@Composable
private fun Players(game: OpenGame, model: AccountViewModel) = Row(Modifier.fillMaxWidth()) {
    for (isBlack in listOf(true, false)) {
        val captures = game.positions[model.shown].run { if (isBlack) capturedByBlack else capturedByWhite }
        Row(
            Modifier.weight(1f).semantics(mergeDescendants = true) {}.padding(12.dp, 8.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            StoneMark(isBlack, stringResource(if (isBlack) R.string.black else R.string.white))
            Column {
                Text(
                    (if (isBlack) game.black else game.white).name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall,
                )
                if (game.phase == "play") Text(timeText(game, isBlack, model.now), style = MaterialTheme.typography.bodySmall)
                if (captures != null) Text(stringResource(R.string.captures, captures), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun Board(model: AccountViewModel, game: OpenGame, modifier: Modifier) {
    val position = game.positions[model.shown]
    val description = listOfNotNull(
        stringResource(R.string.board, game.width, game.height),
        lastMoveText(position, game),
        model.chosen?.let { stringResource(R.string.chosen_point, it.name(game.height)) },
    ).joinToString(". ")
    BoardView(position, model.chosen, game.isBlackToPlay, description, model::choose, modifier)
}

@Composable
private fun lastMoveText(position: Position, game: OpenGame): String? = when {
    position.lastMove != null -> stringResource(R.string.last_move, position.lastMove.name(game.height))
    position.isPass -> stringResource(R.string.last_move, stringResource(R.string.pass))
    else -> null
}

/** What fits under or beside the board; the rest scrolls. */
@Composable
private fun Details(
    model: AccountViewModel,
    game: OpenGame,
    onOpenSite: () -> Unit,
    modifier: Modifier,
    top: @Composable () -> Unit,
) = Column(modifier.verticalScroll(rememberScrollState())) {
    top()
    val position = game.positions[model.shown]
    if (game.positions.size > 1) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            IconButton({ model.showPosition(model.shown - 1) }, enabled = model.shown > 0) {
                Icon(painterResource(R.drawable.ic_back), stringResource(R.string.previous_move))
            }
            Text(
                listOfNotNull(stringResource(R.string.move_number, model.shown, game.moves.size), lastMoveText(position, game))
                    .joinToString("\n"),
                Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )
            IconButton({ model.showPosition(model.shown + 1) }, enabled = model.shown < game.positions.lastIndex) {
                Icon(painterResource(R.drawable.ic_next), stringResource(R.string.next_move))
            }
        }
    }
    Column(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(10.dp)) {
        if (game.phase == "stone removal") Text(stringResource(R.string.finish_on_site))
        val komi = NumberFormat.getInstance(LocalResources.current.configuration.locales[0]).format(game.komi)
        Text(
            listOfNotNull(
                stringResource(R.string.komi, komi),
                rulesText(game.rules),
                if (game.handicap > 0) stringResource(R.string.handicap, game.handicap) else null,
            ).joinToString(" · "),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlineButton(R.string.open_on_site, Modifier.fillMaxWidth(), onClick = onOpenSite)
    }
}

@Composable
fun rulesText(rules: String): String = when (rules) {
    "chinese" -> stringResource(R.string.rules_chinese)
    "japanese" -> stringResource(R.string.rules_japanese)
    "korean" -> stringResource(R.string.rules_korean)
    else -> stringResource(R.string.rules_other, if (rules == "ing") "Ing" else rules.uppercase())
}

/** Whose turn it is and, if it is the user's, the buttons: a touch on the board alone never sends a move. */
@Composable
private fun MoveBar(model: AccountViewModel, game: OpenGame, player: Player) = Column {
    val error = model.error
    if (error != null) ErrorBand(error) else HorizontalDivider()
    Column(Modifier.fillMaxWidth().padding(16.dp, 10.dp), Arrangement.spacedBy(10.dp)) {
        val isMyTurn = game.isTurnOf(player.id)
        val result = game.result
        Text(
            when {
                model.isSending -> stringResource(R.string.sending)
                result != null -> LocalResources.current.result(result)
                game.phase == "play" -> stringResource(if (isMyTurn) R.string.your_turn else R.string.not_your_turn)
                game.phase == "stone removal" -> stringResource(R.string.stone_removal)
                else -> stringResource(R.string.game_over)
            },
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleMedium,
        )
        if (!isMyTurn) return@Column
        var isPassing by rememberSaveable { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlineButton(R.string.pass, enabled = model.canPlay) { isPassing = true }
            val chosen = model.chosen
            Button(model::playChosen, Modifier.weight(1f).heightIn(min = 56.dp), enabled = model.canPlay && chosen != null) {
                Text(
                    if (chosen == null) stringResource(R.string.choose_point)
                    else "${stringResource(R.string.play_here)} · ${chosen.name(game.height)}",
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (isPassing) {
            AlertDialog(
                onDismissRequest = { isPassing = false },
                title = { Text(stringResource(R.string.pass_question)) },
                text = { Text(stringResource(R.string.pass_details)) },
                confirmButton = {
                    TextButton({ isPassing = false; model.pass() }, enabled = model.canPlay) { Text(stringResource(R.string.pass)) }
                },
                dismissButton = { TextButton({ isPassing = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}
