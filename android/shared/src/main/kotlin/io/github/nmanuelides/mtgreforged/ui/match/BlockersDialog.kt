package io.github.nmanuelides.mtgreforged.ui.match

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.nmanuelides.mtgreforged.match.CardUi
import io.github.nmanuelides.mtgreforged.match.ComposeGuiGame
import io.github.nmanuelides.mtgreforged.match.MatchUiState
import io.github.nmanuelides.mtgreforged.ui.components.CARD_ASPECT
import io.github.nmanuelides.mtgreforged.ui.components.CardMark
import io.github.nmanuelides.mtgreforged.ui.components.HoldZoom
import io.github.nmanuelides.mtgreforged.ui.components.tapOrHold
import io.github.nmanuelides.mtgreforged.ui.components.CardTile
import io.github.nmanuelides.mtgreforged.ui.components.OrnateButton
import io.github.nmanuelides.mtgreforged.ui.components.OrnateDialog
import io.github.nmanuelides.mtgreforged.ui.components.OrnateStyle
import io.github.nmanuelides.mtgreforged.ui.components.SectionLabel
import io.github.nmanuelides.mtgreforged.ui.theme.Palette
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private const val ATTACH_PEEK = 0.16f

/**
 * Declaring blockers in a big dialog: the creatures attacking you on the left, yours that can
 * block on the right. Tap an attacker, then the creatures that block it (or the other way round);
 * arrows show each block. "Block" confirms and combat goes on. "See the board" steps aside.
 */
@Composable
fun BlockersDialog(state: MatchUiState, game: ComposeGuiGame) {
    val combat = state.combat ?: return
    val me = state.me ?: return
    var hidden by remember(state.turn) { mutableStateOf(false) }
    if (hidden) {
        Box(Modifier.fillMaxSize().zIndex(5f), contentAlignment = Alignment.BottomCenter) {
            OrnateButton(
                "Back to blockers", { hidden = false }, Modifier.padding(bottom = 120.dp),
                icon = Icons.Default.Shield, style = OrnateStyle.Primary,
            )
        }
        return
    }
    val allCards = state.players.flatMap { it.battlefield }.associateBy { it.id }
    val mine = me.battlefield.map { it.id }.toSet()
    // Attackers coming at me or at my planeswalkers / battles.
    val attackers = combat.attackers.keys.filter { id ->
        val key = combat.defenderKeys[id]
        key == null || key == "p${me.id}" || key.removePrefix("c").toIntOrNull() in mine
    }.mapNotNull { allCards[it] }
    val blockerOf = combat.blockers.flatMap { (attacker, bs) -> bs.map { it to attacker } }.toMap()
    // Only creatures that can really block (no Pacifism'd ones); every untapped one when unknown.
    val blockers = me.battlefield.filter {
        it.isCreature && (it.id in blockerOf || state.blockableIds?.contains(it.id) ?: !it.tapped)
    }
    // Auras and equipment on each creature, shown peeking above it.
    val attachedTo = allCards.values.filter { it.attachedToId != null }.groupBy { it.attachedToId!! }
    val focus = state.blockFocusId

    OrnateDialog(onDismiss = {}, dismissible = false, maxWidth = 900.dp) {
        SectionLabel("Declare blockers")
        Spacer(Modifier.height(6.dp))
        Text(
            when {
                focus != null && focus in combat.attackers -> "Now tap your creatures that will block ${allCards[focus]?.name}."
                focus != null -> "Now tap the attacker that ${allCards[focus]?.name} should block."
                else -> "Tap an attacker, then the creatures that block it. Tap a blocker again to take it out."
            },
            style = MaterialTheme.typography.bodyMedium, color = Palette.InkSoft, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        val bounds = remember { mutableStateMapOf<Int, Rect>() }
        var origin by remember { mutableStateOf(Offset.Zero) }
        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1f, fill = false).clipToBounds()
                .onGloballyPositioned { origin = it.boundsInRoot().topLeft },
        ) {
            val gap = if (maxWidth < 480.dp) 44.dp else 90.dp
            val cardWidth = ((maxWidth - gap) / 2 - 8.dp).coerceIn(70.dp, 118.dp)
            val perRow = (((maxWidth - gap) / 2) / (cardWidth + 6.dp)).toInt().coerceAtLeast(1)
            val scroll = rememberScrollState()
            Row(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                CardColumn(
                    "Attacking you", attackers, perRow, cardWidth, Modifier.weight(1f),
                    mark = { c -> if (c.id == focus) CardMark.Highlighted else CardMark.Selectable },
                    caption = { c -> combat.blockers[c.id].orEmpty().size.let { if (it > 0) "Blocked ×$it" else "Unblocked" } },
                    onTap = { game.tapCard(it.id) },
                    onBounds = { id, r -> bounds[id] = r },
                    attachedTo = attachedTo,
                )
                Spacer(Modifier.width(gap))
                CardColumn(
                    "Your blockers", blockers, perRow, cardWidth, Modifier.weight(1f),
                    mark = { c -> if (c.id == focus || c.id in blockerOf) CardMark.Highlighted else CardMark.Selectable },
                    caption = { c -> blockerOf[c.id]?.let { "Blocks ${allCards[it]?.name.orEmpty()}" } ?: "Not blocking" },
                    onTap = { game.tapCard(it.id) },
                    onBounds = { id, r -> bounds[id] = r },
                    attachedTo = attachedTo,
                )
            }
            // An arrow from each blocker to the attacker it blocks.
            Canvas(Modifier.matchParentSize()) {
                val color = Palette.Terracotta
                blockerOf.forEach { (blocker, attacker) ->
                    val b = bounds[blocker] ?: return@forEach
                    val a = bounds[attacker] ?: return@forEach
                    val start = Offset(b.left, b.center.y) - origin
                    val end = Offset(a.right, a.center.y) - origin
                    drawLine(color, start, end, strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                    val angle = atan2(end.y - start.y, end.x - start.x)
                    val len = 14.dp.toPx()
                    val head = Path().apply {
                        moveTo(end.x, end.y)
                        lineTo(end.x - len * cos(angle - 0.45f), end.y - len * sin(angle - 0.45f))
                        lineTo(end.x - len * cos(angle + 0.45f), end.y - len * sin(angle + 0.45f))
                        close()
                    }
                    drawPath(head, color, style = Fill)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OrnateButton("See the board", { hidden = true }, Modifier.weight(1f), icon = Icons.Default.Visibility, accent = Palette.Slate)
            OrnateButton(
                if (blockerOf.isEmpty()) "No blocks" else "Block", game::pressOk, Modifier.weight(1f),
                style = OrnateStyle.Primary, enabled = state.prompt.okEnabled,
            )
        }
    }
}

@Composable
private fun CardColumn(
    title: String,
    cards: List<CardUi>,
    perRow: Int,
    cardWidth: androidx.compose.ui.unit.Dp,
    modifier: Modifier,
    mark: (CardUi) -> CardMark,
    caption: (CardUi) -> String,
    onTap: (CardUi) -> Unit,
    onBounds: (Int, Rect) -> Unit,
    attachedTo: Map<Int, List<CardUi>>,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, color = Palette.InkSoft)
        if (cards.isEmpty()) Text("None", style = MaterialTheme.typography.bodySmall, color = Palette.InkSoft)
        cards.chunked(perRow).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { card ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(cardWidth)) {
                        val extras = attachedTo[card.id].orEmpty()
                        val peek = cardWidth / CARD_ASPECT * ATTACH_PEEK
                        Box(Modifier.padding(top = peek * extras.size)) {
                            extras.forEachIndexed { i, a ->
                                var held by remember { mutableStateOf(false) }
                                Box(Modifier.offset(y = -(peek * (extras.size - i))).tapOrHold(a.id, onTap = {}, onHold = { h, _ -> held = h })) {
                                    CardTile(a, cardWidth, showTapped = false)
                                    HoldZoom(a, held)
                                }
                            }
                            CardTile(
                                card, cardWidth,
                                Modifier.onGloballyPositioned { onBounds(card.id, it.boundsInRoot()) },
                                mark = mark(card), showTapped = false, onClick = { onTap(card) },
                            )
                        }
                        Text(
                            caption(card), style = MaterialTheme.typography.labelSmall, color = Palette.InkSoft,
                            maxLines = 1, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
