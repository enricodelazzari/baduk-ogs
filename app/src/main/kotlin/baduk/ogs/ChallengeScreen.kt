package baduk.ogs

import android.content.res.Resources
import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.NumberFormat

// How a game begins: a new challenge, or one of somebody else.

/** Always under the list of the games. */
@Composable
fun BeginBar(model: AccountViewModel) = Column(Modifier.navigationBarsPadding()) {
    HorizontalDivider()
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { model.openPage(Page.OPEN_CHALLENGES) }
            .heightIn(min = 48.dp)
            .padding(16.dp, 10.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.open_challenges), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Icon(painterResource(R.drawable.ic_next), null)
    }
    BigButton(stringResource(R.string.new_game), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
        model.openPage(Page.NEW_GAME)
    }
}

@Composable
private fun BigButton(text: String, modifier: Modifier = Modifier, isEnabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 56.dp), isEnabled) { Text(text, textAlign = TextAlign.Center) }

/** What is being sent, or what went wrong; a game that cannot begin here may begin on the site. */
@Composable
fun Notice(model: AccountViewModel, onOpenPage: (Uri) -> Unit) {
    val error = model.error
    if (model.isSending) {
        Text(
            stringResource(R.string.sending),
            Modifier.padding(16.dp, 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleMedium,
        )
    } else if (error != null) {
        ErrorBand(error)
        if (error.message == Problem.CHALLENGE_REFUSED.message) {
            OutlineButton(R.string.open_on_site, Modifier.fillMaxWidth().padding(16.dp, 10.dp)) { onOpenPage(Uri.parse("$SITE/play")) }
        }
    }
}

@Composable
fun NewGameScreen(model: AccountViewModel, onOpenPage: (Uri) -> Unit) {
    BackHandler(onBack = model::close)
    val game = model.newGame
    Scaffold(
        topBar = { TopBar(stringResource(R.string.new_game), model::close) },
        bottomBar = {
            Column(Modifier.navigationBarsPadding().imePadding()) {
                HorizontalDivider()
                Notice(model, onOpenPage)
                BigButton(
                    stringResource(if (game.isOpen) R.string.publish_challenge else R.string.send_challenge),
                    Modifier.padding(16.dp, 12.dp),
                    model.canSendChallenge,
                    model::sendChallenge,
                )
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            Arrangement.spacedBy(18.dp),
        ) {
            Choice(
                R.string.opponent,
                listOf(true, false),
                game.isOpen,
                { stringResource(if (it) R.string.anyone else R.string.a_player) },
                { model.choose(game.copy(isOpen = it)) },
            ) {
                if (game.isOpen) Explanation(stringResource(R.string.anyone_details)) else {
                    OutlinedTextField(
                        model.opponentName,
                        model::writeOpponent,
                        Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.username)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    )
                }
            }
            Choice(R.string.board_size, NewGame.Sizes, game.size, { "$it×$it" }, { model.choose(game.copy(size = it)) })
            Choice(
                R.string.time_per_move,
                NewGame.Days,
                game.days,
                { LocalResources.current.timeSpan(it * DAY_SECONDS) },
                { model.choose(game.copy(days = it)) },
            ) {
                // The same words as for the challenges of the others.
                val terms = parseChallenge(game.json().put("id", 1), isDirect = false)?.terms
                if (terms != null) Explanation(LocalResources.current.timeText(terms.time))
                Explanation(stringResource(R.string.weekends))
            }
            Choice(
                R.string.kind,
                listOf(false, true),
                game.isRanked,
                { stringResource(if (it) R.string.ranked else R.string.friendly) },
                { model.choose(game.copy(isRanked = it)) },
            ) { Explanation(stringResource(if (game.isRanked) R.string.ranked_details else R.string.friendly_details)) }
            if (!game.isRanked) {
                Choice(
                    R.string.your_color,
                    NewGame.Colors,
                    game.color,
                    { stringResource(if (it == "black") R.string.black else if (it == "white") R.string.white else R.string.automatic) },
                    { model.choose(game.copy(color = it)) },
                )
            }
            Choice(R.string.rules, NewGame.Rules, game.rules, { rulesText(it) }, { model.choose(game.copy(rules = it)) })
        }
    }
}

/** One of the [options], with something more [below]. */
@Composable
private fun <T> Choice(
    @StringRes title: Int,
    options: List<T>,
    chosen: T,
    text: @Composable (T) -> String,
    onChoose: (T) -> Unit,
    below: @Composable () -> Unit = {},
) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
    FlowRow(Modifier.selectableGroup(), Arrangement.spacedBy(8.dp)) {
        for (option in options) {
            FilterChip(
                option == chosen,
                { onChoose(option) },
                { Text(text(option), Modifier.padding(vertical = 10.dp)) },
                Modifier.semantics { role = Role.RadioButton },
                leadingIcon = if (option == chosen) ({ Icon(painterResource(R.drawable.ic_check), null) }) else null,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary,
                ),
            )
        }
    }
    below()
}

@Composable
private fun Explanation(text: String) =
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenChallengesScreen(model: AccountViewModel, onOpenPage: (Uri) -> Unit) {
    BackHandler(onBack = model::close)
    Scaffold(
        topBar = { TopBar(stringResource(R.string.open_challenges), model::close) { ReloadButton(model) } },
    ) { padding ->
        Column(Modifier.padding(padding)) {
            Notice(model, onOpenPage)
            val challenges = model.openChallenges
            val player = model.player
            PullToRefreshBox(model.isLoading && challenges != null, model::reload, Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (challenges != null && player != null) {
                        items(challenges, key = { it.key }) { ChallengeRow(it, player, model) }
                        if (challenges.isEmpty()) {
                            item {
                                Column(Modifier.padding(16.dp), Arrangement.spacedBy(14.dp)) {
                                    Text(stringResource(R.string.no_open_challenges))
                                    BigButton(stringResource(R.string.new_game)) { model.openPage(Page.NEW_GAME) }
                                }
                            }
                        }
                    } else if (model.isLoading) {
                        item { Loading() }
                    }
                }
            }
        }
        ChallengeSheet(model)
    }
}

/** A challenge of somebody else; touching it shows the rest. */
@Composable
fun ChallengeRow(challenge: Challenge, player: Player, model: AccountViewModel) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = !model.isSending, role = Role.Button) { model.look(challenge) }
            .heightIn(min = 72.dp)
            .padding(16.dp, 10.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterVertically,
    ) {
        Summary(challengerText(challenge), challenge, player, Modifier.weight(1f))
        Icon(painterResource(R.drawable.ic_next), null)
    }
    HorizontalDivider()
}

/** A challenge of the user, that nobody has accepted yet. */
@Composable
fun WaitingRow(challenge: Challenge, player: Player, model: AccountViewModel) {
    var isWithdrawing by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, top = 10.dp, end = 8.dp, bottom = 10.dp),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        val name = if (challenge.isDirect) challenge.challenged?.name ?: "?" else stringResource(R.string.open_to_anyone)
        Summary(name, challenge, player, Modifier.weight(1f).semantics(mergeDescendants = true) {})
        TextButton({ isWithdrawing = true }, enabled = !model.isSending) { Text(stringResource(R.string.withdraw)) }
    }
    HorizontalDivider()
    if (isWithdrawing) {
        AlertDialog(
            onDismissRequest = { isWithdrawing = false },
            title = { Text(stringResource(R.string.withdraw_question)) },
            confirmButton = {
                TextButton({ isWithdrawing = false; model.remove(challenge) }, enabled = !model.isSending) {
                    Text(stringResource(R.string.withdraw))
                }
            },
            dismissButton = { TextButton({ isWithdrawing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun challengerText(challenge: Challenge): String =
    listOfNotNull(challenge.challenger.name, challenge.challengerRank?.let { LocalResources.current.rank(it) }).joinToString(" · ")

@Composable
private fun Summary(name: String, challenge: Challenge, player: Player, modifier: Modifier) = Column(modifier) {
    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
    val terms = challenge.terms ?: return@Column
    val resources = LocalResources.current
    val color = when (challenge.isBlack(player)) {
        true -> stringResource(R.string.you_play_black)
        false -> stringResource(R.string.you_play_white)
        null -> null
    }
    val handicap = terms.handicap?.takeIf { it > 0 }?.let { stringResource(R.string.handicap, it) }
    Explanation(listOfNotNull(resources.summary(terms), color, handicap).joinToString(" · "))
    Explanation(resources.timeText(terms.time))
}

/** Everything about the challenge that the user has touched, and what they can answer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChallengeSheet(model: AccountViewModel) {
    val challenge = model.challenge ?: return
    val player = model.player ?: return
    val terms = challenge.terms ?: return
    ModalBottomSheet({ model.look(null) }, sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Text(challengerText(challenge), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { for (line in details(challenge, terms, player)) Text(line) }
            Explanation(stringResource(R.string.accept_details))
            BigButton(stringResource(R.string.accept_and_play), isEnabled = !model.isSending) { model.accept(challenge) }
            if (challenge.isDirect) {
                OutlineButton(R.string.decline, Modifier.fillMaxWidth(), !model.isSending) { model.remove(challenge) }
            } else {
                OutlineButton(R.string.cancel, Modifier.fillMaxWidth()) { model.look(null) }
            }
        }
    }
}

@Composable
private fun details(challenge: Challenge, terms: Terms, player: Player): List<String> {
    val resources = LocalResources.current
    val komi = terms.komi?.let { NumberFormat.getInstance(resources.configuration.locales[0]).format(it) }
    return listOfNotNull(
        resources.summary(terms),
        resources.timeText(terms.time),
        if (terms.isPausedOnWeekends) stringResource(R.string.weekends) else null,
        when (challenge.isBlack(player)) {
            true -> stringResource(R.string.you_play_black)
            false -> stringResource(R.string.you_play_white)
            null -> stringResource(R.string.automatic_colors)
        },
        when (terms.handicap) {
            null -> stringResource(R.string.automatic_handicap)
            0 -> stringResource(R.string.no_handicap)
            else -> stringResource(R.string.handicap, terms.handicap)
        },
        if (komi == null) stringResource(R.string.automatic_komi) else stringResource(R.string.komi, komi),
        if (terms.rules.isEmpty()) null else rulesText(terms.rules),
        if (terms.isPrivate) stringResource(R.string.private_game) else null,
        if (terms.isAnalysisDisabled) stringResource(R.string.no_analysis) else null,
    )
}

fun Resources.summary(terms: Terms): String =
    "${terms.width}×${terms.height} · ${getString(if (terms.isRanked) R.string.ranked else R.string.friendly)}"

/** As "12 kyu" or "3 dan". */
fun Resources.rank(rank: Int): String =
    if (rank < 30) getString(R.string.rank_kyu, 30 - rank.coerceAtLeast(0)) else getString(R.string.rank_dan, (rank - 29).coerceAtMost(9))

/** How the clock works, in one sentence. */
fun Resources.timeText(time: TimeRule): String = when (time.system) {
    "fischer" ->
        if (time.max > 0) getString(R.string.fischer, timeSpan(time.main), timeSpan(time.step), timeSpan(time.max))
        else getString(R.string.fischer_no_limit, timeSpan(time.main), timeSpan(time.step))
    "byoyomi" -> getString(R.string.byoyomi, timeSpan(time.main), time.count, timeSpan(time.step))
    "canadian" -> getString(R.string.canadian, timeSpan(time.main), timeSpan(time.step), time.count)
    "simple" -> getString(R.string.simple_time, timeSpan(time.step))
    "absolute" -> getString(R.string.absolute_time, timeSpan(time.main))
    else -> getString(R.string.no_time_limit)
}

private const val DAY_SECONDS = 24 * 60 * 60L

/** As "3 days" or "1 day, 12 hours": at most the two largest units, without those that are 0. */
fun Resources.timeSpan(seconds: Long): String {
    val parts = listOf(
        seconds / DAY_SECONDS to MeasureUnit.DAY,
        seconds / 3600 % 24 to MeasureUnit.HOUR,
        seconds / 60 % 60 to MeasureUnit.MINUTE,
        seconds % 60 to MeasureUnit.SECOND,
    ).filter { it.first > 0 }.take(2).ifEmpty { listOf(0L to MeasureUnit.MINUTE) }
    val measures = parts.map { (count, unit) -> Measure(count, unit) }.toTypedArray()
    return MeasureFormat.getInstance(configuration.locales[0], MeasureFormat.FormatWidth.WIDE).formatMeasures(*measures)
}
