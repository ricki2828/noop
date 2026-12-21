package com.noop.bodyage

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.noop.ui.rememberReduceMotion
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noop.ui.AppViewModel
import com.noop.ui.CardAppearance
import com.noop.ui.CountUpText
import com.noop.ui.LineChart
import com.noop.ui.LiquidVessel
import com.noop.ui.Metrics
import com.noop.ui.NoopCard
import com.noop.ui.NoopType
import com.noop.ui.Overline
import com.noop.ui.Palette
import com.noop.ui.ProfileStore
import com.noop.ui.ScreenScaffold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.roundToInt

// Body Age+ UI (fork-only). Design tokens only (Palette / Metrics / NoopType) and existing Liquid components.
// Every string comes from BodyAgeCopy. Layout follows the design review: number, why, trend.

private const val ANSWERED_COLLAPSE_MS = 1500L

/** Colour for older / younger. Always shown next to text, never alone. */
private fun deltaColor(delta: Double): Color =
    if (delta > 0.5) Palette.statusWarning else if (delta < -0.5) Palette.statusPositive else Palette.textSecondary

/** 0..1 fill for the vessel: half full at your age, fuller the younger you read (Vitality's 2.5 points per year). */
private fun vesselFraction(delta: Double): Double = (0.5 - delta * 2.5 / 100.0).coerceIn(0.0, 1.0)

/** Quiet period after a data change before the (heavy) load re-runs. */
private const val DEBOUNCE_MS = 750L

/** After a failed pass with a snapshot on screen: how many quiet retries, and how far apart. */
private const val MAX_QUIET_RETRIES = 3
private const val QUIET_RETRY_MS = 30_000L

/** Pause between backfill passes, so the UI and database stay responsive while old days are read. */
private const val BACKFILL_PAUSE_MS = 400L

/** Loads the snapshot for the Today card and screen and owns the drinks answer. */
@Composable
fun BodyAgePlusToday(vm: AppViewModel) {
    val context = LocalContext.current
    val profile = remember { ProfileStore.from(context.applicationContext) }
    val days by vm.recentDays.collectAsStateWithLifecycle()
    val store = remember { DrinksStore(vm.repo) }
    val cache = remember { ZoneCache(vm.repo) }
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf<BodyAgeSnapshot?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var seq by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Int?>(null) }
    var saveFailed by remember { mutableStateOf(false) }
    var lastRemaining by remember { mutableIntStateOf(Int.MAX_VALUE) }

    // A cheap change marker (row count + the newest row) instead of keying on the whole list.
    val dataMarker = BodyAgeLoader.changeMarker(days, profile.age, profile.sex, profile.hrZoneSet)
    var dayKey by remember { mutableStateOf(LocalDate.now().toString()) }
    LaunchedEffect(Unit) { // roll the windows over at midnight even when nothing recomposes
        while (true) {
            delay(60_000L)
            val now = LocalDate.now().toString()
            if (now != dayKey) dayKey = now
        }
    }
    var failures by remember { mutableIntStateOf(0) }
    LaunchedEffect(dayKey, dataMarker, seq) {
        delay(DEBOUNCE_MS) // a newer key cancels this effect, so rapid emissions collapse into one load
        try {
            val loaded = withContext(Dispatchers.Default) {
                BodyAgeLoader.load(RepoBodyAgeData(vm.repo, vm.activeStrapId), BodyAgeProfile(profile.age.toDouble(), profile.sex, profile.hrZoneSet), days, store, cache)
            }
            snapshot = loaded
            loadFailed = false
            failures = 0
            if (picked != null && loaded.drinksYesterday != null) picked = null
            // Keep reading old days while each pass makes progress; stop if a pass reads nothing new.
            if (loaded.backfillingDays > 0 && loaded.backfillingDays < lastRemaining) {
                lastRemaining = loaded.backfillingDays
                delay(BACKFILL_PAUSE_MS)
                seq++
            } else if (loaded.backfillingDays == 0) {
                lastRemaining = Int.MAX_VALUE
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadFailed = true
            // With a snapshot already on screen, keep trying quietly a few times (backfill resumes) instead of stalling.
            if (snapshot != null && ++failures <= MAX_QUIET_RETRIES) {
                delay(QUIET_RETRY_MS)
                seq++
            }
        }
    }

    val snap = snapshot
    fun answer(count: Int) {
        // Yesterday from the clock at tap time, not from a snapshot that may predate midnight.
        val day = DrinksStore.yesterdayKey()
        picked = count
        saveFailed = false
        scope.launch {
            val ok = try {
                store.setDrinks(day, count); true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
            if (!ok) { picked = null; saveFailed = true; return@launch }
            delay(ANSWERED_COLLAPSE_MS)
            seq++ // the row stays selected until this reload lands and shows the saved answer
        }
    }

    val retry: () -> Unit = { loadFailed = false; lastRemaining = Int.MAX_VALUE; seq++ }
    Column(verticalArrangement = Arrangement.spacedBy(Metrics.space8)) {
        BodyAgeCard(
            snap, profile.age.toDouble(), failed = loadFailed && snap == null,
            onClick = { if (loadFailed && snap == null) retry() else open = true },
        )
        val reduceMotion = rememberReduceMotion()
        // Enter slower than exit (asymmetric); with animations off both snap.
        AnimatedVisibility(
            visible = snap != null && (snap.drinksYesterday == null || picked != null),
            enter = expandVertically(tween(if (reduceMotion) 0 else 260)) + fadeIn(tween(if (reduceMotion) 0 else 260)),
            exit = shrinkVertically(tween(if (reduceMotion) 0 else 180)) + fadeOut(tween(if (reduceMotion) 0 else 140)),
        ) {
            // Keep the chosen chip lit while the card collapses (picked is cleared when the reload lands).
            val held = remember { mutableStateOf<Int?>(null) }
            if (picked != null) held.value = picked
            NoopCard {
                DrinksRow(selected = if (saveFailed) null else picked ?: held.value, failed = saveFailed, onPick = ::answer)
            }
        }
    }
    if (open) {
        BodyAgeDialog(snap, loadFailed, store, onRetry = retry, onDrinks = { seq++ }, onClose = { open = false })
    }
}

@Composable
private fun BodyAgeCard(snap: BodyAgeSnapshot?, chronoAge: Double, failed: Boolean, onClick: () -> Unit) {
    val result = snap?.result
    val age = result?.bodyAge
    val delta = result?.deltaYears
    val line = when {
        snap != null && snap.result.chronoAge < BodyAgePlus.MIN_AGE -> BodyAgeCopy.UNDER_AGE
        failed -> BodyAgeCopy.LOAD_ERROR + " \u00B7 " + BodyAgeCopy.RETRY
        snap == null -> BodyAgeCopy.LOADING
        age == null || delta == null -> BodyAgeCopy.CARD_EMPTY
        else -> BodyAgeCopy.cardDelta(delta, chronoAge) +
            (if (result.notCounted.isNotEmpty()) BodyAgeCopy.cardPartial(result.notCounted.size) else "")
    }
    val description = if (age != null) "${BodyAgeCopy.NAME}, ${age.roundToInt()}, $line" else "${BodyAgeCopy.NAME}, $line"
    NoopCard(modifier = Modifier.clickable(onClick = onClick).semantics { contentDescription = description }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.space12)) {
            LiquidVessel(
                value = if (delta != null) vesselFraction(delta) else null,
                tint = Palette.chargeColor,
                animated = false,
                modifier = Modifier.size(Metrics.space24 + Metrics.space6),
            )
            Column(modifier = Modifier.weight(1f)) {
                Overline(BodyAgeCopy.NAME)
                Text(
                    line,
                    style = NoopType.subhead,
                    color = if (delta != null) deltaColor(delta) else Palette.textTertiary,
                )
            }
            if (age != null) {
                Text(age.roundToInt().toString(), style = NoopType.number(26f), color = Palette.textPrimary)
            }
            Text("›", style = NoopType.title2, color = Palette.textTertiary)
        }
    }
}

@Composable
private fun DrinksRow(selected: Int?, failed: Boolean, onPick: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Metrics.space8)) {
        Text(BodyAgeCopy.DRINKS_PROMPT, style = NoopType.headline, color = Palette.textPrimary)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Metrics.space8)) {
            BodyAgeCopy.DRINK_CHIPS.forEachIndexed { count, label ->
                DrinkChip(label, BodyAgeCopy.drinkChipDescription(count), selected == count, Modifier.weight(1f)) { onPick(count) }
            }
        }
        if (failed) Text(BodyAgeCopy.DRINKS_NOT_SAVED, style = NoopType.footnote, color = Palette.statusWarning)
    }
}

@Composable
private fun DrinkChip(label: String, description: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(Metrics.cornerPill)
    val reduceMotion = rememberReduceMotion()
    val haptic = LocalHapticFeedback.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val ms = if (reduceMotion) 0 else 140
    val scale by animateFloatAsState(if (pressed && !reduceMotion) 0.94f else 1f, tween(if (reduceMotion) 0 else 90), label = "chipScale")
    val fill by animateColorAsState(if (selected) Palette.accentMuted else Palette.surfaceInset, tween(ms), label = "chipFill")
    val edge by animateColorAsState(if (selected) Palette.hairlineStrong else Palette.hairline, tween(ms), label = "chipEdge")
    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(fill)
            .border(Metrics.divider, edge, shape)
            .clickable(interactionSource = source, indication = LocalIndication.current) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = NoopType.number(18f), color = Palette.textPrimary, modifier = Modifier.padding(vertical = Metrics.space8))
    }
}

/** Horizontal meter: filled share = how much of the target is reached; the rest is what is recoverable. */
@Composable
private fun GapMeter(progress: Float, color: Color) {
    val reduceMotion = rememberReduceMotion()
    val shown by animateFloatAsState(progress, tween(if (reduceMotion) 0 else 400), label = "gap")
    val shape = RoundedCornerShape(Metrics.cornerPill)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(shape)
            .background(Palette.surfaceInset)
            .clearAndSetSemantics {}, // decorative: the row's merged description carries the numbers
    ) {
        Box(modifier = Modifier.fillMaxHeight().fillMaxWidth(shown).clip(shape).background(color))
    }
}

@Composable
private fun BodyAgeDialog(
    snap: BodyAgeSnapshot?, failed: Boolean, store: DrinksStore,
    onRetry: () -> Unit, onDrinks: () -> Unit, onClose: () -> Unit,
) {
    val reduceMotion = rememberReduceMotion()
    // Starts hidden, flips to shown on first composition (enter); closing flips back and only then dismisses (exit).
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    val latestOnClose by rememberUpdatedState(onClose)
    LaunchedEffect(visible.currentState, visible.targetState) {
        if (!visible.currentState && !visible.targetState) latestOnClose()
    }
    val requestClose = { visible.targetState = false }
    Dialog(onDismissRequest = requestClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        AnimatedVisibility(
            visibleState = visible,
            enter = slideInVertically(tween(if (reduceMotion) 0 else 300)) { it / 10 } + fadeIn(tween(if (reduceMotion) 0 else 260)),
            exit = slideOutVertically(tween(if (reduceMotion) 0 else 180)) { it / 14 } + fadeOut(tween(if (reduceMotion) 0 else 160)),
        ) {
            Box(modifier = Modifier.fillMaxSize().background(Palette.surfaceBase)) {
                ScreenScaffold(
                    title = BodyAgeCopy.NAME,
                    subtitle = BodyAgeCopy.SCREEN_SUBTITLE,
                    trailing = { CloseChip(requestClose) },
                ) {
                    if (snap == null && failed) {
                        Text(BodyAgeCopy.LOAD_ERROR, style = NoopType.subhead, color = Palette.statusWarning)
                        ActionChip(BodyAgeCopy.RETRY, onRetry)
                    } else if (snap == null) {
                        Text(BodyAgeCopy.LOADING, style = NoopType.subhead, color = Palette.textTertiary)
                    } else {
                        BodyAgeContent(snap, store, onDrinks)
                    }
                }
            }
        }
    }
}

@Composable
private fun CloseChip(onClose: () -> Unit) = ActionChip(BodyAgeCopy.CLOSE, onClose)

@Composable
private fun ActionChip(label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(Metrics.cornerPill)
    Text(
        label,
        style = NoopType.caption,
        color = Palette.textSecondary,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(shape)
            .background(Palette.surfaceInset)
            .border(Metrics.divider, Palette.hairline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = Metrics.space12, vertical = Metrics.space6),
    )
}

@Composable
private fun BodyAgeContent(snap: BodyAgeSnapshot, store: DrinksStore, onDrinks: () -> Unit) {
    val result = snap.result
    val scope = rememberCoroutineScope()
    var picked by remember(snap.drinksYesterday) { mutableStateOf<Int?>(snap.drinksYesterday) }
    var failed by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(Metrics.gap)) {
        Hero(snap)

        if (result.bodyAge != null) {
            SectionLabel(BodyAgeCopy.SECTION_SHORT)
            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(Metrics.space14)) {
                    if (result.shortfalls.isEmpty()) {
                        Text(BodyAgeCopy.NOTHING_SHORT, style = NoopType.subhead, color = Palette.textSecondary)
                    }
                    result.shortfalls.forEach { f ->
                        val progress = BodyAgeVisuals.progress(f.key, f.actual, f.target)
                        Column(
                            modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                                contentDescription = BodyAgeCopy.shortfallDescription(f.key, f.actual, f.target, f.years) +
                                    ". " + BodyAgeCopy.gapMeterDescription(progress)
                            },
                            verticalArrangement = Arrangement.spacedBy(Metrics.space2),
                        ) {
                            Row(verticalAlignment = Alignment.Top) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(BodyAgeCopy.label(f.key), style = NoopType.headline, color = Palette.textPrimary)
                                    Text(BodyAgeCopy.gap(f.key, f.actual, f.target), style = NoopType.subhead, color = Palette.textSecondary)
                                }
                                Text(BodyAgeCopy.yearsBack(f.years), style = NoopType.subhead, color = Palette.statusWarning)
                            }
                            GapMeter(progress.toFloat(), Palette.statusWarning)
                            Text(BodyAgeCopy.action(f.key), style = NoopType.footnote, color = Palette.textTertiary)
                        }
                    }
                }
            }
            if (result.helping.isNotEmpty()) {
                SectionLabel(BodyAgeCopy.SECTION_HELPING)
                NoopCard {
                    Column(verticalArrangement = Arrangement.spacedBy(Metrics.space8)) {
                        result.helping.forEach { f ->
                            Column(
                                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                                    contentDescription = BodyAgeCopy.helpingDescription(f.key, f.actual, f.target, f.years)
                                },
                                verticalArrangement = Arrangement.spacedBy(Metrics.space4),
                            ) {
                                Text(BodyAgeCopy.helpingLine(f.key, f.actual, f.years), style = NoopType.subhead, color = Palette.statusPositive)
                                GapMeter(BodyAgeVisuals.progress(f.key, f.actual, f.target).toFloat(), Palette.statusPositive)
                            }
                        }
                    }
                }
            }
        }

        SectionLabel(BodyAgeCopy.SECTION_TREND)
        NoopCard {
            Column(verticalArrangement = Arrangement.spacedBy(Metrics.space8)) {
                if (snap.trend.size < 2) {
                    Text(BodyAgeCopy.TREND_EMPTY, style = NoopType.subhead, color = Palette.textTertiary)
                } else {
                    // A new segment id after a missing week makes the chart draw a break, not an interpolated line.
                    var seg = 0
                    val ids = snap.trend.mapIndexed { i, p ->
                        if (i > 0 && p.day.toEpochDay() - snap.trend[i - 1].day.toEpochDay() > 7) seg++
                        "s$seg"
                    }
                    val trendValues = snap.trend.map { it.bodyAge }
                    // Domain always contains the chrono age, so the dashed horizon can never fall off the chart.
                    LineChart(
                        values = trendValues,
                        modifier = Modifier.fillMaxWidth().height(Metrics.chartHeight),
                        color = Palette.chargeColor,
                        segmentIds = ids,
                        yDomain = BodyAgeVisuals.horizonDomain(trendValues, result.chronoAge),
                        baselineValue = result.chronoAge,
                    )
                    Text(
                        BodyAgeCopy.chronoReference(result.chronoAge),
                        style = NoopType.footnote,
                        color = Palette.textTertiary,
                        modifier = Modifier.semantics { contentDescription = BodyAgeCopy.chronoHorizonDescription(result.chronoAge) },
                    )
                }
                if (snap.backfillingDays > 0) {
                    Text(BodyAgeCopy.backfilling(snap.backfillingDays), style = NoopType.footnote, color = Palette.textTertiary)
                }
            }
        }

        SectionLabel(BodyAgeCopy.SECTION_DRINKS)
        NoopCard {
            DrinksRow(selected = picked, failed = failed) { count ->
                picked = count
                failed = false
                scope.launch {
                    val ok = try {
                        store.setDrinks(DrinksStore.yesterdayKey(), count); true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        false
                    }
                    if (ok) onDrinks() else { picked = snap.drinksYesterday; failed = true }
                }
            }
        }

        if (result.notCounted.isNotEmpty()) {
            SectionLabel(BodyAgeCopy.SECTION_NOT_COUNTED)
            NoopCard {
                Column(verticalArrangement = Arrangement.spacedBy(Metrics.space6)) {
                    result.notCounted.forEach {
                        Text(BodyAgeCopy.notCounted(it.key, it.reason), style = NoopType.subhead, color = Palette.textSecondary)
                    }
                }
            }
        }

        val zoneNote = BodyAgeCopy.zoneSource(snap.hrDays, snap.zoneDays)
        if (zoneNote.isNotEmpty()) Text(zoneNote, style = NoopType.footnote, color = Palette.textTertiary)
        Text(BodyAgeCopy.FOOTER, style = NoopType.footnote, color = Palette.textTertiary)
    }
}

@Composable
private fun SectionLabel(text: String) = Overline(text)

@Composable
private fun Hero(snap: BodyAgeSnapshot) {
    val result = snap.result
    val age = result.bodyAge
    val delta = result.deltaYears
    val shape = RoundedCornerShape(Metrics.cardRadius)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.heroFill.copy(alpha = Palette.heroFill.alpha * CardAppearance.opacity))
            .border(Metrics.divider, Palette.heroBorder.copy(alpha = Palette.heroBorder.alpha * CardAppearance.opacity), shape)
            .padding(Metrics.cardPadding),
    ) {
        if (age == null || delta == null) {
            Text(if (result.chronoAge < BodyAgePlus.MIN_AGE) BodyAgeCopy.UNDER_AGE else BodyAgeCopy.HERO_EMPTY, style = NoopType.headline, color = Palette.textPrimary)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Metrics.space16)) {
                val diameter = Metrics.space24 * 4
                Box(modifier = Modifier.size(diameter), contentAlignment = Alignment.Center) {
                    LiquidVessel(value = vesselFraction(delta), tint = Palette.chargeColor, animated = true, modifier = Modifier.size(diameter))
                    CountUpText(
                        value = age,
                        format = { it.roundToInt().toString() },
                        style = NoopType.number(30f, weight = FontWeight.Bold),
                        color = Palette.textPrimary,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(Metrics.space4)) {
                    Text(BodyAgeCopy.heroDelta(delta), style = NoopType.headline, color = deltaColor(delta))
                    Text(BodyAgeCopy.band(result.bandYears), style = NoopType.footnote, color = Palette.textTertiary)
                    snap.thirtyDayChange?.let { change ->
                        snap.thirtyDayFrom?.let { from ->
                            Text(BodyAgeCopy.thirtyDay(change, from), style = NoopType.subhead, color = if (change < 0) Palette.statusPositive else Palette.statusWarning)
                        }
                    }
                }
            }
        }
    }
}
