package baduk.ogs

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Chooses the games to import; those [inBaduk] cannot be chosen again. */
@Composable
fun PickScreen(model: PickViewModel, inBaduk: Set<Long>, onCancel: () -> Unit) {
    val player = model.player
    when {
        player == null -> PlayerScreen(model, "", onCancel)
        model.isChangingPlayer -> {
            BackHandler(onBack = model::keepPlayer)
            PlayerScreen(model, player.name, model::keepPlayer)
        }
        else -> GamesScreen(model, player, inBaduk, onCancel)
    }
}

@Composable
private fun PlayerScreen(model: PickViewModel, oldName: String, onBack: () -> Unit) = Scaffold(
    topBar = { TopBar(stringResource(R.string.app_name), onBack) },
) { padding ->
    var name by rememberSaveable { mutableStateOf(oldName) }
    Column(
        Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        Arrangement.spacedBy(14.dp),
    ) {
        OutlinedTextField(
            name,
            { name = it },
            Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.username)) },
            supportingText = { Text(stringResource(R.string.username_details)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions { model.findPlayer(name) },
        )
        model.searchError?.let { ErrorBand(it) }
        Button(
            { model.findPlayer(name) },
            Modifier.fillMaxWidth().heightIn(min = 56.dp),
            enabled = name.isNotBlank() && !model.isSearching,
        ) {
            Text(stringResource(if (model.isSearching) R.string.searching else R.string.show_games))
        }
    }
}

@Composable
private fun GamesScreen(model: PickViewModel, player: Player, inBaduk: Set<Long>, onCancel: () -> Unit) = Scaffold(
    topBar = {
        TopBar(player.name, onCancel) {
            IconButton(model::changePlayer, enabled = model.progress == null) {
                Icon(painterResource(R.drawable.ic_player), stringResource(R.string.change_player))
            }
        }
    },
    bottomBar = { ImportBar(model) },
) { padding ->
    LazyColumn(Modifier.fillMaxSize().padding(padding)) {
        items(model.games, key = { it.id }) { game ->
            GameRow(game, game.id in inBaduk, game.id in model.chosen, model.progress == null) { model.toggle(game) }
            HorizontalDivider()
        }
        item { ListEnd(model) }
    }
}

/** Loads the next page when it is seen. */
@Composable
private fun ListEnd(model: PickViewModel) {
    val error = model.listError
    when {
        error != null -> Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
            ErrorBand(error)
            OutlineButton(R.string.retry, Modifier.fillMaxWidth(), onClick = model::retry)
        }
        model.hasMore -> {
            // Again after each page: it could have no games to show.
            LaunchedEffect(model.pages) { model.loadMore() }
            val loading = stringResource(R.string.loading)
            Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) {
                CircularProgressIndicator(Modifier.semantics { contentDescription = loading })
            }
        }
        model.games.isEmpty() -> Text(stringResource(R.string.no_games), Modifier.padding(16.dp))
    }
}

/** The whole row chooses the game. */
@Composable
private fun GameRow(game: Game, isInBaduk: Boolean, isChosen: Boolean, isEnabled: Boolean, onToggle: () -> Unit) {
    val resources = LocalResources.current
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (isInBaduk) Modifier.semantics(mergeDescendants = true) { disabled() }
                else Modifier.toggleable(isChosen, enabled = isEnabled, role = Role.Checkbox) { onToggle() },
            )
            .heightIn(min = 72.dp)
            .padding(16.dp, 10.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        StoneMark(game.isBlack)
        Column(Modifier.weight(1f).alpha(if (isInBaduk) 0.7f else 1f)) {
            Text(
                game.opponent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(resources.result(game), style = MaterialTheme.typography.bodyMedium)
            Text(
                "${resources.date(game.endedAt)} · ${game.size}×${game.size}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (isInBaduk) Text(stringResource(R.string.already_in_baduk), style = MaterialTheme.typography.labelMedium)
        }
        if (isInBaduk) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(24.dp))
        else Checkbox(isChosen, onCheckedChange = null, enabled = isEnabled)
    }
}

/** The color of the user, on a piece of board, so that a black stone is seen on a dark screen too. */
@Composable
fun StoneMark(isBlack: Boolean, description: String = stringResource(if (isBlack) R.string.played_black else R.string.played_white)) {
    Box(
        Modifier
            .semantics { contentDescription = description }
            .background(wood, RoundedCornerShape(4.dp))
            .padding(3.dp)
            .size(18.dp)
            .background(if (isBlack) BlackStone else WhiteStone, CircleShape)
            .border(1.dp, if (isBlack) BlackStone else WhiteStoneEdge, CircleShape),
    )
}

@Composable
private fun ImportBar(model: PickViewModel) = Column {
    HorizontalDivider()
    Column(Modifier.navigationBarsPadding().padding(16.dp), Arrangement.spacedBy(14.dp)) {
        model.importError?.let { ErrorBand(it) }
        val count = model.chosen.size
        val progress = model.progress
        if (progress != null) {
            Text(stringResource(R.string.downloading, progress, count), Modifier.keepScreenOn())
            LinearProgressIndicator(
                { progress.toFloat() / count },
                Modifier.fillMaxWidth(),
                gapSize = 0.dp,
                drawStopIndicator = {},
            )
        }
        Button(
            model::importGames,
            Modifier.fillMaxWidth().heightIn(min = 56.dp),
            enabled = count > 0 && progress == null,
        ) {
            Text(if (count == 0) stringResource(R.string.choose_games) else pluralStringResource(R.plurals.import_games, count, count))
        }
    }
}

@Composable
fun ErrorBand(error: Failure) = Row(
    Modifier
        .fillMaxWidth()
        .background(Vermilion)
        .padding(16.dp, 10.dp)
        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    Arrangement.spacedBy(12.dp),
    Alignment.CenterVertically,
) {
    Icon(painterResource(R.drawable.ic_close), null, Modifier.size(28.dp), Color.White)
    Column {
        Text(stringResource(error.message), color = Color.White, style = MaterialTheme.typography.titleMedium)
        if (!error.details.isNullOrEmpty()) Text(error.details, color = Color.White, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun OutlineButton(@StringRes text: Int, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
    OutlinedButton(
        onClick,
        modifier.heightIn(min = 56.dp),
        enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color, disabledContentColor = color),
        border = BorderStroke(2.dp, color),
    ) { Text(stringResource(text)) }
}

/** Without [onBack] there is nothing before this screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopBar(title: String, onBack: (() -> Unit)?, actions: @Composable () -> Unit = {}) = TopAppBar(
    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    navigationIcon = {
        if (onBack != null) IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
    },
    actions = { actions() },
)

private val Points = Regex("""(\d+(?:\.\d+)?) points?""")

/** How [game] went for the user. What OGS says is kept when it is something unusual. */
fun Resources.result(game: Game): String {
    val outcome = game.outcome
    val points = Points.matchEntire(outcome)?.let { it.groupValues[1].toDouble() }
    val isWon = game.isWon
    return when {
        outcome == "Cancellation" -> getString(R.string.canceled)
        isWon == null -> if (points == 0.0) getString(R.string.draw) else outcome.ifEmpty { getString(R.string.no_result) }
        outcome == "Resignation" -> getString(if (isWon) R.string.won_resignation else R.string.lost_resignation)
        outcome == "Timeout" -> getString(if (isWon) R.string.won_time else R.string.lost_time)
        points == 1.0 -> getString(if (isWon) R.string.won_one_point else R.string.lost_one_point)
        points != null -> {
            val number = NumberFormat.getInstance(configuration.locales[0]).format(points)
            getString(if (isWon) R.string.won_points else R.string.lost_points, number)
        }
        else -> {
            val result = getString(if (isWon) R.string.won else R.string.lost)
            if (outcome.isEmpty()) result else "$result ($outcome)"
        }
    }
}

private fun Resources.date(millis: Long): String =
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(configuration.locales[0])
        .format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))
