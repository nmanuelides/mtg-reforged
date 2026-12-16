package io.github.nmanuelides.mtgreforged.match

import forge.game.card.CardView
import forge.game.phase.PhaseType

/** Immutable snapshot of a card, safe to hand to Compose. */
data class CardUi(
    /** A foil printing: tiles get a rainbow sheen. */
    val foil: Boolean = false,
    /** Shown in the hand but castable from another zone ("Exile", "Graveyard"…): warp, flashback… */
    val fromZone: String? = null,
    /** Keyword abilities it has now that its printed text doesn't give it (kicker, an aura, a pump...). */
    val gained: List<String> = emptyList(),
    val id: Int,
    val name: String,
    val imageKey: String?,
    val manaCost: String,
    val typeLine: String,
    val text: String,
    val power: Int?,
    val toughness: Int?,
    val loyalty: String?,
    val isCreature: Boolean,
    val isLand: Boolean,
    val tapped: Boolean,
    val sick: Boolean,
    val faceDown: Boolean,
    val token: Boolean,
    val damage: Int,
    val counters: List<Pair<String, Int>>,
    val attachedToId: Int?,
    val controllerId: Int?,
    /** Goaded: it must attack each combat, and not the player who goaded it. Drawn with a red glow. */
    val goaded: Boolean = false,
    /** Double-faced cards: the picture of the other face, null for one-faced cards. */
    val backKey: String? = null,
) {
    companion object {
        fun from(cv: CardView, visible: Boolean = true): CardUi {
            val state = cv.currentState
            val hidden = !visible || cv.isFaceDown && state == null
            val type = state?.type
            return CardUi(
                id = cv.id,
                name = if (hidden) "?" else state?.name ?: cv.name,
                imageKey = when {
                    !visible -> null
                    cv.isFaceDown -> cv.facedownImageKey
                    else -> state?.imageKey
                },
                manaCost = if (hidden) "" else state?.manaCost?.toString().orEmpty(),
                typeLine = if (hidden) "" else type?.toString().orEmpty(),
                text = if (hidden) "" else runCatching { cv.getText(state, null) }.getOrNull().orEmpty().stripHtml(),
                power = if (type?.isCreature == true) state.power else null,
                toughness = if (type?.isCreature == true) state.toughness else null,
                loyalty = state?.loyalty?.takeIf { type?.isPlaneswalker == true },
                isCreature = type?.isCreature == true,
                isLand = type?.isLand == true,
                tapped = cv.isTapped,
                sick = cv.isSick,
                faceDown = cv.isFaceDown,
                token = cv.isToken,
                damage = cv.damage,
                counters = cv.counters?.entrySet()?.map { it.element.toString() to it.count }.orEmpty(),
                attachedToId = cv.attachedTo?.id,
                gained = if (hidden || type?.isCreature != true) emptyList() else gainedKeywords(state),
                controllerId = cv.controller?.id,
                backKey = if (!visible || cv.isFaceDown) null else runCatching {
                    cv.alternateState?.imageKey?.takeIf { it.isNotBlank() && it != state?.imageKey }
                }.getOrNull(),
            )
        }
    }
}

private val SHOWN_KEYWORDS = listOf(
    "FLYING", "REACH", "FIRST_STRIKE", "DOUBLE_STRIKE", "TRAMPLE", "DEATHTOUCH", "LIFELINK", "VIGILANCE",
    "HASTE", "MENACE", "HEXPROOF", "SHROUD", "INDESTRUCTIBLE", "PROTECTION", "WARD", "DEFENDER", "INTIMIDATE", "FEAR",
).mapNotNull { runCatching { forge.game.keyword.Keyword.valueOf(it) }.getOrNull() }

/** Keywords the card has now but its own text doesn't start a line or a comma list with. */
private fun gainedKeywords(state: forge.game.card.CardView.CardStateView): List<String> = runCatching {
    val printed = state.oracleText.orEmpty().lowercase().split('\n', ',', ';').map { it.trim() }
    SHOWN_KEYWORDS.filter { k ->
        state.hasKeyword(k) && printed.none { it.startsWith(k.toString().lowercase()) }
    }.map { it.toString() }
}.getOrDefault(emptyList())

// Forge marks up reminder text with <span> tags meant for its desktop renderer.
private val htmlTag = Regex("<[^>]+>")
private fun String.stripHtml() = replace("<br>", "\n").replace(htmlTag, "").replace("&nbsp;", " ").trim()

data class PlayerUi(
    val id: Int,
    /** Seat in turn order from the match start: 0 = this device's player; picks the avatar. */
    val seat: Int = 0,
    val name: String,
    val isAi: Boolean,
    val isLocal: Boolean,
    val life: Int,
    val poison: Int,
    val handSize: Int,
    val librarySize: Int,
    val hand: List<CardUi>,
    val battlefield: List<CardUi>,
    val graveyard: List<CardUi>,
    val exile: List<CardUi>,
    val command: List<CardUi>,
    /** Combat damage this player has taken from each commander, by commander name. */
    val commanderDamage: List<Pair<String, Int>>,
    val mana: Map<Byte, Int>,
    val isActive: Boolean,
    val hasLost: Boolean,
)

data class StackItemUi(
    val id: Int,
    val text: String,
    val source: CardUi?,
    val controllerName: String,
    /** What it targets, as BoardPositions keys ("c<cardId>" / "p<playerId>"). */
    val targets: List<String> = emptyList(),
)

data class CombatUi(
    val attackers: Map<Int, Int?>,
    val blockers: Map<Int, List<Int>>,
    /** What each attacker attacks, as a BoardPositions key ("p<playerId>" or "c<planeswalker/battle id>"). */
    val defenderKeys: Map<Int, String> = emptyMap(),
)

data class GameOverUi(val title: String, val youWon: Boolean, val matchOver: Boolean)

data class PromptBarUi(
    val message: String = "",
    val card: CardUi? = null,
    val okLabel: String = "OK",
    val cancelLabel: String = "Cancel",
    val okEnabled: Boolean = false,
    val cancelEnabled: Boolean = false,
    /** OK would pass priority (skip ahead through phases); the UI asks for a swipe instead of a tap. */
    val passesPriority: Boolean = false,
)

/** Choosing permanents on the board (e.g. Tragic Arrogance): the options, by whose they are. */
data class BoardChoiceUi(
    val groups: List<Pair<String, List<CardUi>>>,
    val selectedIds: Set<Int>,
    /** What was already chosen while this spell resolves, oldest first. */
    val history: List<String>,
)

/** Cards to pick that aren't on the table (graveyard, exile, library…), shown in a carousel. */
data class ZoneChoiceUi(
    /** Each card with where it is, e.g. "Your graveyard". */
    val cards: List<Pair<CardUi, String>>,
    val selectedIds: Set<Int>,
    /** Some valid picks are also on the battlefield, so the carousel can step aside. */
    val alsoOnBoard: Boolean,
)

data class MatchUiState(
    /** An earlier point of the game can be restored right now (see ComposeGuiGame.undo). */
    val canUndo: Boolean = false,
    val boardChoice: BoardChoiceUi? = null,
    /** While declaring blockers: the creature or attacker picked first (highlighted). */
    val blockFocusId: Int? = null,
    /** My creatures that can block right now (null when unknown, e.g. on a network guest). */
    val blockableIds: Set<Int>? = null,
    /** This player is declaring blockers now (the blockers dialog is up). */
    val declaringBlocks: Boolean = false,
    /** Each player's latest play from the log (by player name), phase / turn lines left out. */
    val lastActions: Map<String, String> = emptyMap(),
    /** The latest play of the whole game, whoever made it (phase / turn / mana lines left out). */
    val lastPlay: String? = null,
    /** Undo was asked while the AI was playing; it happens when the game hands control back. */
    val undoPending: Boolean = false,
    /** Why undo isn't available (the game couldn't be copied), if that's the reason. */
    val undoError: String? = null,
    val players: List<PlayerUi> = emptyList(),
    val turn: Int = 0,
    val phase: PhaseType? = null,
    val activePlayerId: Int? = null,
    val stack: List<StackItemUi> = emptyList(),
    val combat: CombatUi? = null,
    val prompt: PromptBarUi = PromptBarUi(),
    val selectableIds: Set<Int> = emptySet(),
    val zoneChoice: ZoneChoiceUi? = null,
    val highlightedIds: Set<Int> = emptySet(),
    /** Players the engine is currently asking us to pick from (start player, targets...). */
    val choosablePlayerIds: Set<Int> = emptySet(),
    /** While declaring attackers: the player (or planeswalker) new attackers will target. */
    val attackTargetId: Int? = null,
    val log: List<String> = emptyList(),
    /** The game log, newest first, with players and cards resolved for the log sheet. */
    val logEntries: List<LogEntryUi> = emptyList(),
    val gameOver: GameOverUi? = null,
) {
    val me: PlayerUi? get() = players.firstOrNull { it.isLocal }
    val opponents: List<PlayerUi> get() = players.filter { !it.isLocal }
}

/** What a log line is about; phases, turns and mana stay plain lines, the rest are action cards. */
enum class LogKind { Turn, Phase, Mana, Info, Cast, Resolve, Land, Combat, Damage, Life, Zone, Other }

/** One game log line for the log sheet. [index] counts from the first line of the game. */
data class LogEntryUi(
    val index: Int,
    val kind: LogKind,
    val text: String,
    val playerSeat: Int?,
    val playerName: String?,
    /** The player's commander, for their portrait when they have no avatar picture. */
    val playerCommander: String?,
    val cards: List<CardUi>,
    /** The game can go back to just before this line (it's within the undo history). */
    val canRewind: Boolean,
)
