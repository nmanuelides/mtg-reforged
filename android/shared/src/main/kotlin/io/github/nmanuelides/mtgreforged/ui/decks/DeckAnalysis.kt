package io.github.nmanuelides.mtgreforged.ui.decks

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import forge.card.MagicColor
import forge.item.PaperCard
import io.github.nmanuelides.mtgreforged.engine.Engine
import io.github.nmanuelides.mtgreforged.match.CardUi
import io.github.nmanuelides.mtgreforged.ui.components.CardTile
import io.github.nmanuelides.mtgreforged.ui.components.ManaPip
import io.github.nmanuelides.mtgreforged.ui.components.ManaSymbol
import io.github.nmanuelides.mtgreforged.ui.components.OrnateButton
import io.github.nmanuelides.mtgreforged.ui.components.OrnateDialog
import io.github.nmanuelides.mtgreforged.ui.components.OrnateStyle
import io.github.nmanuelides.mtgreforged.ui.components.SectionLabel
import io.github.nmanuelides.mtgreforged.ui.components.ornateFrame
import io.github.nmanuelides.mtgreforged.ui.components.paper
import io.github.nmanuelides.mtgreforged.ui.theme.Cinzel
import io.github.nmanuelides.mtgreforged.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

// ---- The numbers -------------------------------------------------------------------

/** What a card does for the deck, read from its rules text. */
internal enum class Role(val label: String, val color: () -> Color, val target: Int, val hint: String) {
    Ramp("Ramp", { Palette.Sage }, 10, "Mana rocks, dorks and land search"),
    Draw("Card draw", { Palette.Slate }, 10, "Cards that draw or give card advantage"),
    Removal("Removal", { Palette.Terracotta }, 8, "Answers to one threat"),
    Wipe("Board wipes", { Palette.Plum }, 3, "Answers to many threats at once"),
    Counter("Counterspells", { Palette.Slate }, 0, "Stops spells on the stack"),
    Protection("Protection", { Palette.Ochre }, 3, "Hexproof, indestructible, phasing"),
    Tutor("Tutors", { Palette.Ochre }, 0, "Finds a specific card"),
}

private val DRAW = Regex("""\bdraws? (a|an|one|two|three|four|five|x|that many|cards?|\d+)\b""")
private val REMOVAL = Regex(
    """(destroy|exile) (up to \w+ )?(another )?target|deals? (\d+|x) damage to (any target|target (creature|planeswalker|permanent))|""" +
        """return (up to \w+ )?target (nonland )?(creature|permanent|nonland permanent)[^.]* to (its|their) owner'?s? hand|\bfights?\b|""" +
        """target (creature|player) (sacrifices|gets -)""",
)
private val WIPE = Regex("""(destroy|exile) (all|each)|all (other )?creatures get -|deals? (\d+|x) damage to each creature|each player sacrifices""")
private val RAMP = Regex("""\badd \{|add (one|two|three) mana|search your library for (up to \w+ )?(a |an )?(basic )?(land|forest|plains|island|swamp|mountain)""")
private val PROTECT = Regex("""\b(hexproof|indestructible|shroud|phase out|phases out|protection from)\b""")

internal fun rolesOf(card: PaperCard): Set<Role> {
    val r = card.rules
    if (r.type.isLand) return emptySet()
    val text = r.oracleText.orEmpty().lowercase()
    val roles = HashSet<Role>()
    if (RAMP.containsMatchIn(text)) roles += Role.Ramp
    if (DRAW.containsMatchIn(text)) roles += Role.Draw
    if (WIPE.containsMatchIn(text)) roles += Role.Wipe
    else if (REMOVAL.containsMatchIn(text)) roles += Role.Removal
    if ("counter target" in text) roles += Role.Counter
    // A creature with hexproof protects itself; only cards that give protection count.
    if (PROTECT.containsMatchIn(text) && (!r.type.isCreature || "you control" in text) && ("target" in text || "you control" in text || r.type.isEquipment || r.type.isAura)) roles += Role.Protection
    if ("search your library for" in text && !Regex("""search your library for (up to \w+ )?(a |an |two )?(basic )?(land|forest|plains|island|swamp|mountain)""").containsMatchIn(text)) roles += Role.Tutor
    return roles
}

private val BASIC_TYPES = listOf("Plains" to MagicColor.WHITE, "Island" to MagicColor.BLUE, "Swamp" to MagicColor.BLACK, "Mountain" to MagicColor.RED, "Forest" to MagicColor.GREEN)
private val ADD = Regex("""\{([WUBRG])\}""")

/** The colours a land can make: basic land types, the symbols after "Add", or "any color". */
private fun landColors(card: PaperCard, identity: Byte): Byte {
    val r = card.rules
    var mask = 0
    BASIC_TYPES.forEach { (type, color) -> if (r.type.hasSubtype(type)) mask = mask or color.toInt() }
    val text = r.oracleText.orEmpty()
    val lower = text.lowercase()
    if ("any color" in lower || "any one color" in lower || "any type" in lower) mask = mask or identity.toInt()
    text.lines().filter { "Add" in it }.forEach { line ->
        ADD.findAll(line).forEach { m -> mask = mask or MagicColor.fromName(m.groupValues[1][0]).toInt() }
    }
    return mask.toByte()
}

internal class DeckStats(
    val commanders: List<PaperCard>,
    /** Main deck cards, one entry per copy. */
    val library: List<PaperCard>,
    val format: Engine.Format,
) {
    val size = library.size
    val lands = library.count { it.rules.type.isLand }
    private val spells = library.filterNot { it.rules.type.isLand }
    val avgCmc = if (spells.isEmpty()) 0.0 else spells.sumOf { it.rules.manaCost.cmc } / spells.size.toDouble()

    /** Cheap (up to 2 mana) ramp and card draw, and the rest of the ramp: they lower how many lands the deck needs. */
    val cheapRampDraw = spells.count { it.rules.manaCost.cmc <= 2 && (Role.Ramp in rolesOf(it) || Role.Draw in rolesOf(it)) }
    val otherRamp = spells.count { it.rules.manaCost.cmc > 2 && Role.Ramp in rolesOf(it) }

    /**
     * Karsten's numbers (99-card Commander, 60-card decks): mana value raises the need, cheap ramp
     * and draw lower it (0.28 lands each); pricier ramp counts half as much.
     */
    val recommendedLands: Int =
        if (format == Engine.Format.Commander) (31.42 + 3.13 * avgCmc - 0.28 * cheapRampDraw - 0.14 * otherRamp).roundToInt().coerceIn(28, 42)
        else (14.6 + 1.6 * avgCmc - 0.2 * cheapRampDraw - 0.1 * otherRamp).roundToInt().coerceIn(14, 27)

    // ---- Commander brackets (WotC's Game Changers list and the objective rules) ----
    val gameChangers = (commanders + library).filter { it.name in GAME_CHANGERS || it.name.substringBefore(" // ") in GAME_CHANGERS }.distinctBy { it.name }
    val landDenial = library.filter { LAND_DENIAL.containsMatchIn(it.rules.oracleText.orEmpty().lowercase()) }.distinctBy { it.name }
    val extraTurns = library.filter { "extra turn" in it.rules.oracleText.orEmpty().lowercase() }.distinctBy { it.name }
    val tutors = library.filter { Role.Tutor in rolesOf(it) }.distinctBy { it.name }

    /** The lowest bracket the rules allow; 1 (Exhibition) and 5 (cEDH) depend on intent, not cards. */
    val bracket: Int = when {
        gameChangers.size > 3 || landDenial.isNotEmpty() -> 4
        gameChangers.isNotEmpty() || extraTurns.size > 1 -> 3
        else -> 2
    }

    /** Spells per mana value (0..7+), split into creatures and the rest. */
    val curve: List<Pair<Int, Int>> = (0..7).map { v ->
        val at = spells.filter { if (v == 7) it.rules.manaCost.cmc >= 7 else it.rules.manaCost.cmc == v }
        at.count { it.rules.type.isCreature } to at.count { !it.rules.type.isCreature }
    }

    val types: List<Triple<String, Int, Color>> = listOf(
        Triple("Creatures", library.count { it.rules.type.isCreature }, Palette.Sage),
        Triple("Instants", library.count { it.rules.type.isInstant }, Palette.Slate),
        Triple("Sorceries", library.count { it.rules.type.isSorcery }, Palette.Terracotta),
        Triple("Artifacts", library.count { it.rules.type.isArtifact && !it.rules.type.isCreature && !it.rules.type.isLand }, Color(0xFF9A8F80)),
        Triple("Enchantments", library.count { it.rules.type.isEnchantment && !it.rules.type.isCreature }, Palette.Ochre),
        Triple("Planeswalkers", library.count { it.rules.type.isPlaneswalker }, Palette.Plum),
        Triple("Lands", lands, Color(0xFF8C6A4F)),
    ).filter { it.second > 0 }

    private val identity: Byte = run {
        var m = 0
        (commanders + library).forEach { m = m or it.rules.colorIdentity.color.toInt() }
        m.toByte()
    }

    /** Per colour: coloured symbols in the spells' costs, and lands that make it. */
    val colors: List<Triple<ManaPip, Int, Int>> = ManaPip.WUBRG.map { pip ->
        val c = pip.toColorByte()
        val pips = (commanders + spells).sumOf { card -> card.rules.manaCost.count { s -> !s.isGeneric && (s.colorMask.toInt() and c.toInt()) != 0 } }
        val sources = library.count { it.rules.type.isLand && (landColors(it, identity).toInt() and c.toInt()) != 0 }
        Triple(pip, pips, sources)
    }.filter { it.second > 0 || it.third > 0 }

    /**
     * The deck's basic lands (Plains to Forest, snow ones too) split again by colour, in the same
     * proportion as the coloured symbols in the costs (largest remainders get the leftovers).
     * Per colour: (pip, basics of it now, basics suggested).
     */
    val basicsTotal: Int = library.count { basicPipOf(it) != null }
    val basicSplit: List<Triple<ManaPip, Int, Int>> = run {
        val asked = colors.filter { it.second > 0 }
        val total = asked.sumOf { it.second }
        if (basicsTotal == 0 || total == 0) return@run emptyList()
        val exact = asked.map { it.first to basicsTotal * it.second / total.toDouble() }
        val floors = exact.associate { (pip, x) -> pip to x.toInt() }.toMutableMap()
        var left = basicsTotal - floors.values.sum()
        exact.sortedByDescending { (_, x) -> x - x.toInt() }.forEach { (pip, _) -> if (left > 0) { floors[pip] = floors.getValue(pip) + 1; left-- } }
        val now = library.mapNotNull { basicPipOf(it) }.groupingBy { it }.eachCount()
        // Colours with basics but no symbols show too, suggesting none.
        (asked.map { it.first } + now.keys.filter { k -> asked.none { it.first == k } }).map { pip ->
            Triple(pip, now[pip] ?: 0, floors[pip] ?: 0)
        }
    }

    val roles: Map<Role, List<PaperCard>> = Role.entries.associateWith { role -> library.filter { role in rolesOf(it) }.distinct() }
    fun roleCount(role: Role) = library.count { role in rolesOf(it) }

    /** Chance of exactly k lands in the opening 7. */
    val openingLands: List<Double> = (0..7).map { k -> hyper(size, lands, 7, k) }

    /** Chance of having hit every land drop up to turn t (on the play), t = 1..8. */
    val landDrops: List<Double> = (1..8).map { t -> atLeast(size, lands, 7 + t - 1, t) }

    fun drawnBy(copies: Int, turn: Int, onPlay: Boolean = true): Double = atLeast(size, copies, 7 + turn - (if (onPlay) 1 else 0), 1)
}

/** WotC's Commander Game Changers (from Scryfall, is:gamechanger). */
private val GAME_CHANGERS = "Ad Nauseam|Ancient Tomb|Aura Shards|Biorhythm|Bolas's Citadel|Braids, Cabal Minion|Chrome Mox|Coalition Victory|Consecrated Sphinx|Crop Rotation|Cyclonic Rift|Demonic Tutor|Drannith Magistrate|Enlightened Tutor|Farewell|Field of the Dead|Fierce Guardianship|Force of Will|Gaea's Cradle|Gamble|Gifts Ungiven|Glacial Chasm|Grand Arbiter Augustin IV|Grim Monolith|Humility|Imperial Seal|Intuition|Jeska's Will|Lion's Eye Diamond|Mana Vault|Mishra's Workshop|Mox Diamond|Mystical Tutor|Narset, Parter of Veils|Natural Order|Necropotence|Notion Thief|Opposition Agent|Orcish Bowmasters|Panoptic Mirror|Rhystic Study|Seedborn Muse|Serra's Sanctum|Smothering Tithe|Survival of the Fittest|Teferi's Protection|Tergrid, God of Fright|Thassa's Oracle|The One Ring|The Tabernacle at Pendrell Vale|Underworld Breach|Vampiric Tutor|Worldly Tutor".split('|').toSet()

private val LAND_DENIAL = Regex("""destroy all (nonbasic )?lands|each player sacrifices (all|\w+) lands|lands don't untap|return all lands|destroy all permanents|exile all lands""")

/** The colour of a basic land (snow-covered too); null for anything else. */
private fun basicPipOf(card: PaperCard): ManaPip? {
    if (!card.rules.type.isBasic || !card.rules.type.isLand) return null
    return when (card.name.removePrefix("Snow-Covered ")) {
        "Plains" -> ManaPip.White
        "Island" -> ManaPip.Blue
        "Swamp" -> ManaPip.Black
        "Mountain" -> ManaPip.Red
        "Forest" -> ManaPip.Green
        else -> null
    }
}

private fun ManaPip.basicName(): String = when (this) {
    ManaPip.White -> "Plains"
    ManaPip.Blue -> "Island"
    ManaPip.Black -> "Swamp"
    ManaPip.Red -> "Mountain"
    else -> "Forest"
}

private fun ManaPip.toColorByte(): Byte = when (this) {
    ManaPip.White -> MagicColor.WHITE
    ManaPip.Blue -> MagicColor.BLUE
    ManaPip.Black -> MagicColor.BLACK
    ManaPip.Red -> MagicColor.RED
    ManaPip.Green -> MagicColor.GREEN
    ManaPip.Colorless -> MagicColor.COLORLESS
}

/** ln C(n, k), so big decks don't overflow. */
private fun lnChoose(n: Int, k: Int): Double {
    if (k < 0 || k > n) return Double.NEGATIVE_INFINITY
    var s = 0.0
    for (i in 1..k) s += kotlin.math.ln((n - k + i).toDouble() / i)
    return s
}

/** Hypergeometric: exactly [k] hits drawing [draws] from [n] cards of which [hits] are hits. */
private fun hyper(n: Int, hits: Int, draws: Int, k: Int): Double {
    if (n <= 0 || draws > n) return 0.0
    val v = lnChoose(hits, k) + lnChoose(n - hits, draws - k) - lnChoose(n, draws)
    return if (v == Double.NEGATIVE_INFINITY) 0.0 else kotlin.math.exp(v)
}

private fun atLeast(n: Int, hits: Int, draws: Int, k: Int): Double {
    val d = draws.coerceAtMost(n)
    return (k..d).sumOf { hyper(n, hits, d, it) }.coerceIn(0.0, 1.0)
}

private fun pct(p: Double) = "${(p * 100).roundToInt()}%"

// ---- The dialog --------------------------------------------------------------------

private enum class Tab(val label: String) { Overview("Overview"), Bracket("Bracket"), Legality("Legality"), Roles("Roles"), Odds("Odds"), Hand("Sample hand") }

/** A big window with charts that sum the deck up at a glance; the sample hand tab plays out opening hands. */
@Composable
internal fun DeckAnalysisDialog(draft: DeckDraft, format: Engine.Format, onDismiss: () -> Unit) {
    val stats = remember(draft.commander.toMap(), draft.main.toMap()) {
        DeckStats(
            draft.commander.flatMap { (c, n) -> List(n) { c } },
            draft.main.flatMap { (c, n) -> List(n) { c } },
            format,
        )
    }
    var tab by remember { mutableStateOf(Tab.Overview) }
    OrnateDialog(onDismiss = onDismiss, maxWidth = 1180.dp) {
        SectionLabel("Deck analysis")
        Spacer(Modifier.height(10.dp))
        // A tab strip: the open page is filled in, the others are outlined.
        Row(
            Modifier.horizontalScroll(rememberScrollState()).border(1.5.dp, Palette.LineStrong, RoundedCornerShape(10.dp)).padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Tab.entries.filter { (it != Tab.Bracket || format == Engine.Format.Commander) && (it != Tab.Legality || format == Engine.Format.Constructed) }.forEach { t ->
                val on = t == tab
                Text(
                    t.label,
                    Modifier
                        .background(if (on) Palette.Terracotta else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable { tab = t }
                        .padding(horizontal = 18.dp, vertical = 9.dp),
                    fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    color = if (on) Palette.OnAccent else Palette.Ink,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Box(Modifier.fillMaxWidth().heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
            if (stats.size == 0) {
                Text("Add some cards to the deck first.", style = MaterialTheme.typography.bodyLarge, color = Palette.InkSoft)
            } else when (tab) {
                Tab.Overview -> Overview(stats)
                Tab.Bracket -> BracketPage(stats)
                Tab.Legality -> LegalityPage(stats)
                Tab.Roles -> Roles(stats)
                Tab.Odds -> Odds(stats)
                Tab.Hand -> SampleHand(stats)
            }
        }
        Spacer(Modifier.height(12.dp))
        OrnateButton("Close", onDismiss, Modifier.fillMaxWidth(), accent = Palette.Slate)
    }
}

/** Two or three columns on wide windows, one on phones. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Panels(vararg panels: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = when {
            maxWidth > 980.dp -> 3
            maxWidth > 620.dp -> 2
            else -> 1
        }
        val w = (maxWidth - 14.dp * (cols - 1)) / cols
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            panels.forEachIndexed { i, p -> Box(Modifier.width(w).appear(i)) { p() } }
        }
    }
}

@Composable
private fun Panel(title: String, subtitle: String? = null, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().paper(Palette.PaperLight).ornateFrame(Palette.Line, inset = 2.dp, corners = false).padding(14.dp),
    ) {
        Text(title, fontFamily = Cinzel, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = Palette.Ink)
        subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.InkSoft) }
        Spacer(Modifier.height(10.dp))
        content()
    }
}

/** Panels rise into place one after another. */
private fun Modifier.appear(order: Int): Modifier = composed {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) { delay(order * 70L); p.animateTo(1f, tween(450, easing = FastOutSlowInEasing)) }
    graphicsLayer { alpha = p.value; translationY = (1f - p.value) * 40f }
}

/** 0 → 1 once, after [delayMs]: drives bars growing and arcs sweeping in. */
@Composable
private fun grow(delayMs: Long = 0): Float {
    val p = remember { Animatable(0f) }
    LaunchedEffect(Unit) { delay(delayMs); p.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) }
    return p.value
}

@Composable
private fun BigNumber(value: String, label: String, color: Color = Palette.Terracotta, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 28.sp, color = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Palette.InkSoft, textAlign = TextAlign.Center)
    }
}

// ---- Overview ------------------------------------------------------------------------

@Composable
private fun Overview(s: DeckStats) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().appear(0), horizontalArrangement = Arrangement.SpaceEvenly) {
            BigNumber("${s.size + s.commanders.size}", "cards")
            BigNumber("%.2f".format(s.avgCmc), "average mana value", Palette.Slate)
            BigNumber("${s.lands}", "lands", Color(0xFF8C6A4F))
            BigNumber("${s.recommendedLands}", "lands suggested", Palette.Sage)
        }
        Text(
            "Suggested from the average mana value, ${s.cheapRampDraw} cheap ramp or draw spells (up to 2 mana) and ${s.otherRamp} other ramp spells.",
            Modifier.fillMaxWidth().appear(0), style = MaterialTheme.typography.bodyMedium, color = Palette.InkSoft, textAlign = TextAlign.Center,
        )
        Panels(
            { CurvePanel(s) },
            { TypesPanel(s) },
            { ColorsPanel(s) },
            { BasicsPanel(s) },
        )
    }
}

@Composable
private fun CurvePanel(s: DeckStats) {
    Panel("Mana curve", "Spells by mana value · creatures and other spells") {
        val p = grow(150)
        val max = (s.curve.maxOfOrNull { it.first + it.second } ?: 1).coerceAtLeast(1)
        Row(Modifier.fillMaxWidth().height(170.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
            s.curve.forEachIndexed { v, (creatures, others) ->
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                    val total = creatures + others
                    if (total > 0) Text("$total", style = MaterialTheme.typography.labelSmall, color = Palette.Ink)
                    // Each bar starts a little later than the one before.
                    val bar = ((p * 8f - v * 0.6f) / 3f).coerceIn(0f, 1f)
                    Canvas(Modifier.fillMaxWidth().height((130 * total / max.toFloat()).dp)) {
                        val h = size.height * bar
                        val ch = if (total == 0) 0f else h * creatures / total
                        val r = CornerRadius(6f, 6f)
                        drawRoundRect(Palette.Slate, Offset(0f, size.height - h), Size(size.width, h - ch), r)
                        drawRoundRect(Palette.Sage, Offset(0f, size.height - ch), Size(size.width, ch), r)
                    }
                    Text(if (v == 7) "7+" else "$v", style = MaterialTheme.typography.labelMedium, color = Palette.InkSoft)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Legend(Palette.Sage, "Creatures")
            Legend(Palette.Slate, "Other spells")
        }
    }
}

@Composable
private fun Legend(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).background(color, CircleShape))
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = Palette.InkSoft)
    }
}

@Composable
private fun TypesPanel(s: DeckStats) {
    Panel("Card types") {
        val p = grow(250)
        val total = s.types.sumOf { it.second }.coerceAtLeast(1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(150.dp)) {
                    val stroke = 26.dp.toPx()
                    var start = -90f
                    s.types.forEach { (_, n, color) ->
                        val sweep = 360f * n / total * p
                        drawArc(color, start, (sweep - 1.5f).coerceAtLeast(0f), false, style = Stroke(stroke), topLeft = Offset(stroke / 2, stroke / 2), size = Size(size.width - stroke, size.height - stroke))
                        start += sweep
                    }
                }
                Text("${s.size}", fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = Palette.Ink)
            }
            Spacer(Modifier.width(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                s.types.forEach { (label, n, color) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(color, CircleShape))
                        Spacer(Modifier.width(6.dp))
                        Text("$label  ", style = MaterialTheme.typography.bodyMedium, color = Palette.Ink)
                        Text("$n", style = MaterialTheme.typography.bodyMedium, color = Palette.InkSoft, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorsPanel(s: DeckStats) {
    Panel("Colors", "Share of colored symbols in costs vs share of lands that make each color") {
        val p = grow(350)
        val pips = s.colors.sumOf { it.second }.coerceAtLeast(1)
        val sources = s.colors.sumOf { it.third }.coerceAtLeast(1)
        if (s.colors.isEmpty()) Text("Colorless deck.", style = MaterialTheme.typography.bodyMedium, color = Palette.InkSoft)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            s.colors.forEach { (pip, n, src) ->
                val need = n / pips.toFloat()
                val have = src / sources.toFloat()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ManaSymbol(pip, 26.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Meter(need * p, pip.ink(), "$n symbols · ${pct(need.toDouble())}")
                        Meter(have * p, Color(0xFF8C6A4F), "$src lands · ${pct(have.toDouble())}")
                    }
                }
                // Short on sources: a third less than the share of symbols asks for.
                if (n > 0 && have < need * 0.67f) {
                    Text("  Few ${pip.label.lowercase()} sources for how much the spells ask for.", style = MaterialTheme.typography.bodySmall, color = Palette.Terracotta)
                }
            }
        }
    }
}

/** A strong fill per colour (the pastel discs are too pale for bars). */
private fun ManaPip.ink(): Color = when (this) {
    ManaPip.White -> Palette.Ochre
    ManaPip.Blue -> Palette.Slate
    ManaPip.Black -> Palette.Plum
    ManaPip.Red -> Palette.Terracotta
    ManaPip.Green -> Palette.Sage
    ManaPip.Colorless -> Color(0xFF9A8F80)
}

@Composable
private fun Meter(fraction: Float, color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(16.dp).background(Palette.Paper, RoundedCornerShape(8.dp)).border(1.dp, Palette.Line, RoundedCornerShape(8.dp))) {
            Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(color, RoundedCornerShape(8.dp)))
        }
        Text(label, Modifier.width(136.dp).padding(start = 10.dp), fontSize = 14.sp, color = Palette.Ink, fontWeight = FontWeight.SemiBold)
    }
}

// ---- Roles ---------------------------------------------------------------------------

@Composable
private fun Roles(s: DeckStats) {
    val commander = s.format == Engine.Format.Commander
    var open by remember { mutableStateOf<Role?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            if (commander) "What the deck's cards do, next to the usual Commander guideline. Read from the cards' rules text, so it's an estimate."
            else "What the deck's cards do. Read from the cards' rules text, so it's an estimate.",
            style = MaterialTheme.typography.bodyMedium, color = Palette.InkSoft,
        )
        Role.entries.forEachIndexed { i, role ->
            val n = s.roleCount(role)
            val target = if (commander) role.target else 0
            val p = grow(100L + i * 90)
            val scale = maxOf(n, target, 1) * 1.15f
            Column(Modifier.fillMaxWidth().appear(i).clickable { open = if (open == role) null else role }.padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.width(190.dp)) {
                        Text(role.label, fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Palette.Ink)
                        Text(role.hint, style = MaterialTheme.typography.bodySmall, color = Palette.InkSoft)
                    }
                    Box(Modifier.weight(1f).height(26.dp)) {
                        Canvas(Modifier.fillMaxWidth().height(26.dp)) {
                            drawRoundRect(Palette.Paper, size = size, cornerRadius = CornerRadius(13f, 13f))
                            val w = size.width * (n / scale) * p
                            drawRoundRect(role.color(), size = Size(w, size.height), cornerRadius = CornerRadius(13f, 13f))
                            if (target > 0) {
                                val x = size.width * target / scale
                                drawLine(Palette.Ink, Offset(x, -2f), Offset(x, size.height + 2f), strokeWidth = 3f, cap = StrokeCap.Round)
                            }
                        }
                    }
                    Text("$n", Modifier.width(44.dp).padding(start = 10.dp), fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Palette.Ink)
                    Text(
                        when {
                            target == 0 -> ""
                            n >= target -> "✓ enough"
                            else -> "${target - n} short"
                        },
                        Modifier.width(104.dp),
                        fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 15.sp,
                        color = if (target == 0 || n >= target) Palette.Sage else Palette.Terracotta,
                    )
                }
                AnimatedVisibility(open == role) {
                    val cards = s.roles[role].orEmpty()
                    Text(
                        if (cards.isEmpty()) "None found." else cards.joinToString(" · ") { it.name },
                        Modifier.padding(start = 190.dp, top = 4.dp),
                        style = MaterialTheme.typography.bodySmall, color = Palette.Ink,
                    )
                }
            }
        }
        Text("Tap a role to see its cards. The dark line marks the guideline.", style = MaterialTheme.typography.bodySmall, color = Palette.InkSoft)
    }
}

// ---- Odds ----------------------------------------------------------------------------

@Composable
private fun Odds(s: DeckStats) {
    val keep = (2..4).sumOf { s.openingLands[it] }
    val commanderCmc = s.commanders.firstOrNull()?.rules?.manaCost?.cmc
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth().appear(0), horizontalArrangement = Arrangement.SpaceEvenly) {
            BigNumber(pct(keep), "opening hands with 2–4 lands", Palette.Sage)
            if (commanderCmc != null && commanderCmc in 1..8) {
                BigNumber(pct(s.landDrops[commanderCmc - 1]), "commander on curve (turn $commanderCmc)", Palette.Plum)
            }
            BigNumber(pct(s.landDrops[3]), "4th land drop on turn 4", Palette.Slate)
        }
        Panels(
            { OpeningLandsPanel(s) },
            { LandDropsPanel(s) },
            { FindCardPanel(s) },
        )
    }
}

@Composable
private fun OpeningLandsPanel(s: DeckStats) {
    Panel("Lands in the opening hand", "Chance of each number of lands in 7 cards") {
        val p = grow(150)
        val max = (s.openingLands.maxOrNull() ?: 1.0).coerceAtLeast(0.01)
        Row(Modifier.fillMaxWidth().height(170.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
            s.openingLands.forEachIndexed { k, chance ->
                val good = k in 2..4
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                    Text(pct(chance), fontSize = 10.sp, color = Palette.Ink)
                    Box(
                        Modifier.fillMaxWidth().height((120 * chance / max * p).dp.coerceAtLeast(2.dp))
                            .background(if (good) Palette.Sage else Palette.Terracotta.copy(alpha = 0.7f), RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp)),
                    )
                    Text("$k", style = MaterialTheme.typography.labelMedium, color = Palette.InkSoft)
                }
            }
        }
    }
}

@Composable
private fun LandDropsPanel(s: DeckStats) {
    Panel("Hitting land drops", "Chance of having a land for every turn so far, on the play") {
        val p = grow(250)
        val line = Palette.Slate
        val grid = Palette.Line
        Canvas(Modifier.fillMaxWidth().height(160.dp)) {
            val n = s.landDrops.size
            listOf(0.25f, 0.5f, 0.75f, 1f).forEach { y ->
                val yy = size.height * (1 - y)
                drawLine(grid, Offset(0f, yy), Offset(size.width, yy), strokeWidth = 1f)
            }
            val pts = s.landDrops.mapIndexed { i, v -> Offset(size.width * i / (n - 1), size.height * (1 - v.toFloat())) }
            val path = Path()
            val shown = (p * (n - 1)).coerceAtLeast(0f)
            pts.forEachIndexed { i, o ->
                if (i > shown + 1) return@forEachIndexed
                val pt = if (i > shown) {
                    val prev = pts[i - 1]; val f = shown - (i - 1)
                    Offset(prev.x + (o.x - prev.x) * f, prev.y + (o.y - prev.y) * f)
                } else o
                if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                if (i <= shown) drawCircle(line, 5f, pt)
            }
            drawPath(path, line, style = Stroke(4f, cap = StrokeCap.Round))
        }
        Row(Modifier.fillMaxWidth()) {
            s.landDrops.forEachIndexed { i, v ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("T${i + 1}", style = MaterialTheme.typography.labelSmall, color = Palette.InkSoft)
                    Text(pct(v), fontSize = 10.sp, color = Palette.Ink)
                }
            }
        }
    }
}

@Composable
private fun FindCardPanel(s: DeckStats) {
    // In a singleton deck every card is as likely as any other, so what matters is finding *any*
    // card that does a job; specific cards are offered only when the deck runs several copies.
    val choices = remember(s) {
        val kinds = Role.entries.mapNotNull { r -> s.roleCount(r).takeIf { it > 0 }?.let { "Any ${r.label.lowercase()} ($it)" to it } } +
            listOf("Any land (${s.lands})" to s.lands)
        val copies = s.library.groupingBy { it.name }.eachCount().filter { it.value > 1 && !s.library.first { c -> c.name == it.key }.rules.type.isBasic }
            .toList().sortedBy { it.first }.map { (n, c) -> "$n ×$c" to c }
        kinds + copies
    }
    var picked by remember(s) { mutableStateOf(choices.firstOrNull()) }
    var menu by remember { mutableStateOf(false) }
    Panel("Finding what you need", "Chance of having drawn at least one by each turn, on the play") {
        Box {
            OrnateButton((picked?.first ?: "Pick") + " ▾", { menu = true }, Modifier.fillMaxWidth(), height = 40.dp, textStyle = MaterialTheme.typography.labelMedium)
            DropdownMenu(menu, { menu = false }, Modifier.heightIn(max = 360.dp)) {
                choices.forEach { c -> DropdownMenuItem({ Text(c.first) }, { picked = c; menu = false }) }
            }
        }
        Spacer(Modifier.height(10.dp))
        val pick = picked ?: return@Panel
        val p = grow(100)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 2, 3, 4, 5, 6, 8, 10).forEach { t ->
                val chance = s.drawnBy(pick.second, t)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Turn $t", Modifier.width(64.dp), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Palette.InkSoft)
                    Box(Modifier.weight(1f)) { Meter((chance * p).toFloat(), Palette.Ochre, pct(chance)) }
                }
            }
        }
    }
}

// ---- Bracket ---------------------------------------------------------------------------

private val BRACKET_NAMES = mapOf(1 to "Exhibition", 2 to "Core", 3 to "Upgraded", 4 to "Optimized", 5 to "cEDH")

@Composable
private fun BracketPage(s: DeckStats) {
    val p = grow(100)
    Column(verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // The five brackets as steps, this deck's one raised and filled.
        Row(Modifier.appear(0), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            (1..5).forEach { b ->
                val on = b == s.bracket
                val h = (46 + b * 14).dp
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.width(78.dp).height(h * (if (on) p else 1f).coerceAtLeast(0.3f))
                            .background(if (on) Palette.Terracotta else Palette.Paper, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                            .border(1.5.dp, if (on) Palette.Terracotta else Palette.Line, RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("$b", fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 26.sp, color = if (on) Palette.OnAccent else Palette.InkSoft)
                    }
                    Text(BRACKET_NAMES.getValue(b), fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = if (on) Palette.Terracotta else Palette.InkSoft)
                }
            }
        }
        Text(
            "Bracket ${s.bracket} · ${BRACKET_NAMES.getValue(s.bracket)}",
            Modifier.appear(1), fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 26.sp, color = Palette.Ink,
        )
        Text(
            when (s.bracket) {
                2 -> "No Game Changers, no mass land denial and no chained extra turns: a Core deck. If it's built on purpose to be casual or themed above all, call it Bracket 1."
                3 -> "1 to 3 Game Changers or 2 or more extra-turn cards: an Upgraded deck."
                else -> "More than three Game Changers or mass land denial: at least Optimized. A deck tuned to win as fast as possible is Bracket 5 (cEDH)."
            },
            Modifier.appear(1).fillMaxWidth(), style = MaterialTheme.typography.bodyLarge, color = Palette.InkSoft, textAlign = TextAlign.Center,
        )
        Panels(
            { BracketRule("Game Changers", "${s.gameChangers.size}", "None in Brackets 1–2, 1 to 3 make it Bracket 3, 4 or more make it Bracket 4", s.gameChangers, s.gameChangers.size > 3, s.gameChangers.isNotEmpty()) },
            { BracketRule("Mass land denial", "${s.landDenial.size}", "Any of these makes it Bracket 4", s.landDenial, s.landDenial.isNotEmpty(), false) },
            { BracketRule("Extra turns", "${s.extraTurns.size}", "Brackets 1–2 allow few and never chained. Here 2 or more make it Bracket 3", s.extraTurns, false, s.extraTurns.size > 1) },
            { BracketRule("Tutors", "${s.tutors.size}", "For reference only: since October 2025 WotC no longer limits tutors in any bracket. The strongest ones count as Game Changers", s.tutors, false, false) },
        )
        Text(
            "Two-card infinite combos also count (none below Bracket 3, none early in Bracket 3) but can't be detected from the cards alone: check those yourself.",
            Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, color = Palette.InkSoft, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun BracketRule(title: String, value: String, rule: String, cards: List<PaperCard>, pushesTo4: Boolean, pushesTo3: Boolean) {
    Panel(title, rule) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                value, fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 30.sp,
                color = when { pushesTo4 -> Palette.Terracotta; pushesTo3 -> Palette.Ochre; else -> Palette.Sage },
            )
            Spacer(Modifier.width(12.dp))
            Text(
                if (cards.isEmpty()) "None." else cards.joinToString(" · ") { it.name },
                style = MaterialTheme.typography.bodyMedium, color = Palette.Ink,
            )
        }
    }
}

// ---- Sample hand ---------------------------------------------------------------------

@Composable
private fun SampleHand(s: DeckStats) {
    // A fresh shuffle per deal; the hand is drawn from its top.
    var shuffle by remember(s) { mutableStateOf(s.library.shuffled()) }
    var drawn by remember(s) { mutableIntStateOf(7) }
    var mulligans by remember(s) { mutableIntStateOf(0) }
    val bottomed = remember(s) { mutableStateListOf<Int>() }
    var deal by remember { mutableIntStateOf(0) }
    val toBottom = mulligans - bottomed.size
    // Commander's first mulligan is free.
    val free = if (s.format == Engine.Format.Commander && mulligans == 1) 1 else 0

    fun newHand(mull: Int) {
        shuffle = s.library.shuffled(); drawn = 7; mulligans = mull; bottomed.clear(); deal++
    }

    val hand = shuffle.take(drawn.coerceAtMost(shuffle.size)).withIndex().filter { it.index !in bottomed }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            when {
                toBottom - free > 0 -> "Mulligan $mulligans: tap ${toBottom - free} card${if (toBottom - free > 1) "s" else ""} to put on the bottom."
                drawn > 7 -> "Turn ${drawn - 7 + 1} (on the draw: turn ${drawn - 7})."
                else -> "Opening hand"
            },
            style = MaterialTheme.typography.titleSmall, color = if (toBottom - free > 0) Palette.Terracotta else Palette.Ink,
        )
        // What the hand holds right now.
        val lands = hand.count { it.value.rules.type.isLand }
        val creatures = hand.count { it.value.rules.type.isCreature }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HandCount(lands, if (lands == 1) "land" else "lands", Palette.Sage)
            HandCount(creatures, if (creatures == 1) "creature" else "creatures", Palette.Terracotta)
            HandCount(hand.size - lands - creatures, if (hand.size - lands - creatures == 1) "other spell" else "other spells", Palette.Slate)
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val perRow = 7
            val w = ((maxWidth - 8.dp * (perRow - 1)) / perRow).coerceAtMost(150.dp)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                hand.forEach { (i, card) ->
                    androidx.compose.runtime.key(deal, i) { DealtCard(card, w, i % 7, enabled = toBottom - free > 0) { bottomed += i } }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OrnateButton("New hand", { newHand(0) }, icon = Icons.Default.Autorenew, style = OrnateStyle.Primary)
            OrnateButton("Mulligan", { newHand(mulligans + 1) }, icon = Icons.Default.Replay, accent = Palette.Plum, enabled = mulligans < 6)
            OrnateButton("Draw", { drawn++ }, icon = Icons.Default.Layers, accent = Palette.Slate, enabled = toBottom - free <= 0 && drawn < shuffle.size)
        }
        Spacer(Modifier.height(6.dp))
        SimulatedHands(s)
    }
}

/** 100 random opening hands of 7: how often each number of lands and of creatures came up. */
@Composable
private fun SimulatedHands(s: DeckStats) {
    var run by remember(s) { mutableIntStateOf(0) }
    val hands = 100
    val result = remember(s, run) {
        val lands = IntArray(8)
        val creatures = IntArray(8)
        repeat(hands) {
            val hand = s.library.shuffled().take(7)
            lands[hand.count { it.rules.type.isLand }]++
            creatures[hand.count { it.rules.type.isCreature }]++
        }
        lands to creatures
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("$hands simulated hands")
            Spacer(Modifier.width(12.dp))
            OrnateButton("Simulate again", { run++ }, icon = Icons.Default.Autorenew, accent = Palette.Slate)
        }
        androidx.compose.runtime.key(run) {
            Panels(
                { HandSpread("Lands in the hand", result.first, hands, Color(0xFF8C6A4F), "land") },
                { HandSpread("Creatures in the hand", result.second, hands, Palette.Sage, "creature") },
            )
        }
    }
}

@Composable
private fun HandSpread(title: String, counts: IntArray, hands: Int, color: Color, noun: String) {
    val last = counts.indexOfLast { it > 0 }.coerceAtLeast(0)
    val avg = counts.withIndex().sumOf { (n, c) -> n * c } / hands.toDouble()
    Panel(title, "Average %.1f per hand".format(avg)) {
        val p = grow(150)
        val top = (counts.maxOrNull() ?: 1).coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            (0..last).forEach { n ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (n == 0) "No ${noun}s" else "$n $noun${if (n > 1) "s" else ""}",
                        Modifier.width(104.dp), fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Palette.Ink,
                    )
                    Box(Modifier.weight(1f)) {
                        Meter(counts[n] / top.toFloat() * p, color, "${(counts[n] * 100 / hands)}%")
                    }
                }
            }
        }
    }
}

/** A card dealt onto the table: flies in from the deck and settles with a small bounce. */
@Composable
private fun DealtCard(card: PaperCard, width: Dp, order: Int, enabled: Boolean, onBottom: () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(order * 90L); shown = true }
    val lift by animateFloatAsState(if (shown) 1f else 0f, spring(dampingRatio = 0.62f, stiffness = 260f), label = "deal")
    val ui = remember(card) { CardUi.fromPaper(card) }
    Box(
        Modifier.graphicsLayer {
            alpha = lift.coerceIn(0f, 1f)
            translationY = (1f - lift) * -260f
            rotationZ = (1f - lift) * (order - 3) * 6f
        },
    ) {
        CardTile(ui, width, showTapped = false, onClick = if (enabled) onBottom else null)
    }
}

@Composable
private fun HandCount(value: Int, label: String, color: Color) {
    Row(
        Modifier.background(color.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .border(1.5.dp, color, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$value", fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 24.sp, color = color)
        Spacer(Modifier.width(8.dp))
        Text(label, fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Palette.Ink)
    }
}

// ---- Legality --------------------------------------------------------------------------

/** Why a 60-card deck is or isn't legal in one constructed format. */
private class FormatCheck(val name: String, val problems: List<Pair<String, List<String>>>) {
    val legal get() = problems.isEmpty()
}

/** The deck against each constructed format: size, copies, banned / restricted cards and sets. */
private fun formatChecks(library: List<PaperCard>): List<FormatCheck> {
    val copies = library.groupingBy { it.name }.eachCount()
    val distinct = library.distinctBy { it.name }
    val tooMany = distinct.filter { c ->
        !forge.deck.DeckFormat.canHaveAnyNumberOf(c) &&
            copies.getValue(c.name) > (forge.deck.DeckFormat.canHaveSpecificNumberInDeck(c) ?: 4)
    }.map { "${it.name} (${copies.getValue(it.name)})" }
    return Engine.Legality.entries.filter { it != Engine.Legality.Any }.mapNotNull { l ->
        val format = runCatching { forge.model.FModel.getFormats().getFormat(l.name) }.getOrNull() ?: return@mapNotNull null
        val problems = mutableListOf<Pair<String, List<String>>>()
        if (library.size < 60) problems += "Only ${library.size} cards: needs at least 60" to emptyList()
        if (tooMany.isNotEmpty()) problems += "More than 4 copies" to tooMany
        val banned = format.bannedCardNames.toSet()
        val restricted = format.restrictedCards.toSet()
        val illegal = distinct.filter { runCatching { !format.filterRules.test(it) }.getOrDefault(false) }
        illegal.filter { it.name in banned }.takeIf { it.isNotEmpty() }?.let { problems += "Banned" to it.map { c -> c.name } }
        illegal.filter { it.name !in banned }.takeIf { it.isNotEmpty() }?.let {
            problems += (if (l == Engine.Legality.Pauper) "Not common, or not in the format" else "Not in the format's sets") to it.map { c -> c.name }
        }
        distinct.filter { it.name in restricted && copies.getValue(it.name) > 1 }.takeIf { it.isNotEmpty() }
            ?.let { problems += "Restricted: only 1 copy allowed" to it.map { c -> c.name } }
        FormatCheck(l.label, problems)
    }
}

@Composable
private fun LegalityPage(s: DeckStats) {
    val checks = remember(s) { runCatching { formatChecks(s.library) }.getOrDefault(emptyList()) }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val legalIn = checks.filter { it.legal }.joinToString(", ") { it.name }
        Text(
            if (legalIn.isEmpty()) "Not legal in any constructed format yet" else "Legal in $legalIn",
            Modifier.appear(0).fillMaxWidth(), fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 22.sp,
            color = Palette.Ink, textAlign = TextAlign.Center,
        )
        Panels(*checks.mapIndexed { i, c -> @Composable { Box(Modifier.appear(i + 1)) { FormatPanel(c) } } }.toTypedArray())
    }
}

@Composable
private fun FormatPanel(c: FormatCheck) {
    val color = if (c.legal) Palette.Sage else Palette.Terracotta
    Panel(c.name) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
                    Text(if (c.legal) "✓" else "✗", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = Color.White)
                }
                Spacer(Modifier.width(10.dp))
                Text(if (c.legal) "Legal" else "Not legal", fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = color)
            }
            c.problems.forEach { (why, cards) ->
                Column {
                    Text(why, fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Palette.Ink)
                    if (cards.isNotEmpty()) {
                        Text(cards.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = Palette.InkSoft)
                    }
                }
            }
        }
    }
}

@Composable
private fun BasicsPanel(s: DeckStats) {
    Panel("Basic lands", "Your ${s.basicsTotal} basic lands split like the colored symbols in the costs") {
        if (s.basicSplit.isEmpty()) {
            Text(
                if (s.basicsTotal == 0) "No basic lands in the deck yet." else "No colored symbols in the costs to split them by.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.InkSoft,
            )
            return@Panel
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            s.basicSplit.forEach { (pip, now, suggested) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ManaSymbol(pip, 26.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(pip.basicName(), Modifier.weight(1f), fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Palette.Ink)
                    Text("$suggested", fontFamily = Cinzel, fontWeight = FontWeight.Bold, fontSize = 26.sp, color = pip.ink())
                    Spacer(Modifier.width(10.dp))
                    val diff = suggested - now
                    Text(
                        when {
                            diff > 0 -> "now $now · add $diff"
                            diff < 0 -> "now $now · cut ${-diff}"
                            else -> "now $now · right"
                        },
                        Modifier.width(118.dp), style = MaterialTheme.typography.bodyMedium,
                        color = if (diff == 0) Palette.Sage else Palette.Terracotta, fontWeight = FontWeight.Bold,
                    )
                }
            }
            Text(
                "Dual lands and other nonbasic lands aren't moved: only the basics are split again.",
                style = MaterialTheme.typography.bodySmall, color = Palette.InkSoft,
            )
        }
    }
}
