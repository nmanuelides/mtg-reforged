package io.github.nmanuelides.mtgreforged

import io.github.nmanuelides.mtgreforged.engine.Engine
import io.github.nmanuelides.mtgreforged.engine.Prompt
import io.github.nmanuelides.mtgreforged.engine.PromptHost
import io.github.nmanuelides.mtgreforged.engine.SavedGame
import io.github.nmanuelides.mtgreforged.platform.DesktopContext
import kotlin.system.exitProcess

/**
 * Headless card check: `--card-test <state file> <card to cast> [target name]` loads a board
 * (Forge GameState text, human = this player) against the AI, casts the card from hand, taps
 * [target] whenever the game asks for targets, answers dialogs with their defaults and logs
 * every prompt, until the stack is empty again.
 */
fun cardTest(context: DesktopContext, args: List<String>): Nothing {
    fun log(msg: String) = println("[CARD] $msg").also { System.out.flush() }
    val stateText = java.io.File(args[0]).readText()
    val cast = args[1]
    val target = args.getOrNull(2)
    Engine.start(context)
    while (Engine.status.value != Engine.Status.Ready) {
        if (Engine.status.value is Engine.Status.Failed) { log("boot failed"); exitProcess(2) }
        Thread.sleep(200)
    }
    Thread({ Thread.sleep(4 * 60_000L); log("TIMEOUT"); exitProcess(3) }, "card-test timeout").apply { isDaemon = true }.start()
    val format = Engine.Format.Constructed
    val deck = Engine.decks(format).first()
    Engine.resume(
        SavedGame(
            format,
            listOf(SavedGame.Seat("Player", true, deck.name, deck.file.path), SavedGame.Seat("AI", false, deck.name, deck.file.path)),
            stateText, 3, System.currentTimeMillis(),
        ),
    )
    var casted = System.getenv("CARD_EXILE") == "1"
    var last = ""
    var pick = 0
    var recast = false
    var quiet = 0
    while (true) {
        Thread.sleep(300)
        val game = Engine.match.value ?: continue
        val s = game.state.value
        val pending = PromptHost.current.value
        if (pending != null) {
            log("dialog ${pending.prompt.javaClass.simpleName}: ${pending.prompt}".take(300))
            pending.answer(
                when (val p = pending.prompt) {
                    is Prompt.Message -> Unit
                    is Prompt.Options -> p.defaultOption
                    is Prompt.Input -> p.initial
                    is Prompt.Choose -> System.getenv("CARD_PICK")?.toIntOrNull()?.takeIf { pick < 1 }?.let { pick++; listOf(it) }
                        ?: (0 until p.min.coerceAtLeast(0)).toList()
                    is Prompt.Order -> p.items.indices.toList()
                    is Prompt.Distribute -> p.initial
                },
            )
            continue
        }
        val sig = "t${s.turn} ${s.phase} prompt='${s.prompt.message.take(140).replace('\n', ' ')}' ok=${s.prompt.okEnabled}/${s.prompt.okLabel} selectable=${s.selectableIds.size} stack=${s.stack.size} mana=${s.me?.mana}"
        if (sig != last) { log(sig); last = sig; quiet = 0 } else quiet++
        val me = s.me ?: continue
        val handCard = me.hand.firstOrNull { it.name == cast }
        val wanted = s.opponents.flatMap { it.battlefield }.firstOrNull { it.name == target && it.id in s.selectableIds }
        when {
            !casted && handCard != null && s.prompt.passesPriority -> { log("casting ${handCard.name}"); casted = true; game.tapCard(handCard.id) }
            wanted != null && quiet == 2 -> { log("targeting ${wanted.name}"); game.tapCard(wanted.id) }
            System.getenv("CARD_WARP") == "1" && casted && (s.turn >= 3 || System.getenv("CARD_EXILE") == "1") && s.activePlayerId == me.id && s.phase == forge.game.phase.PhaseType.MAIN1 && s.prompt.passesPriority && quiet > 2 && !recast -> {
                log("hand now: " + me.hand.joinToString { "${it.name}${it.fromZone?.let { z -> " [from $z]" } ?: ""}" } + " | exile: " + me.exile.joinToString { it.name } + " | command: " + me.command.joinToString { it.name })
                val again = me.command.firstOrNull { it.name == cast && it.fromZone != null }
                if (again == null) { log("NOT IN HAND"); exitProcess(1) }
                recast = true; game.tapCard(again.id)
            }
            System.getenv("CARD_WARP") == "1" && !recast && casted && quiet > 3 && s.prompt.okEnabled -> game.pressOk()
            System.getenv("CARD_WARP") == "1" && !recast -> {}
            casted && s.stack.isEmpty() && s.prompt.passesPriority && quiet > 3 -> {
                log("DONE. opponent board: " + s.opponents.flatMap { it.battlefield }.joinToString { "${it.name} dmg=${it.damage}" })
                log("my board: " + me.battlefield.joinToString { it.name })
                exitProcess(0)
            }
            quiet == 4 && s.prompt.okEnabled -> game.pressOk()
        }
    }
}

/**
 * `--combat-test <state file> combat|main2`: attacks with every creature on turn 3, then either
 * undoes at the declare-blockers stop (should land at the beginning of combat, no damage dealt) or
 * plays a land in main 2 and undoes it (combat damage must stay). Logs life totals around the undo.
 */
fun combatTest(context: DesktopContext, args: List<String>): Nothing {
    fun log(msg: String) = println("[COMBAT] $msg").also { System.out.flush() }
    val stateText = java.io.File(args[0]).readText()
    val mode = args.getOrElse(1) { "combat" }
    Engine.start(context)
    while (Engine.status.value != Engine.Status.Ready) {
        if (Engine.status.value is Engine.Status.Failed) { log("boot failed"); exitProcess(2) }
        Thread.sleep(200)
    }
    Thread({ Thread.sleep(4 * 60_000L); log("TIMEOUT"); exitProcess(3) }, "combat-test timeout").apply { isDaemon = true }.start()
    val format = Engine.Format.Constructed
    val deck = Engine.decks(format).first()
    Engine.resume(
        SavedGame(
            format,
            listOf(SavedGame.Seat("Player", true, deck.name, deck.file.path)) +
                (1..(System.getenv("COMBAT_AIS")?.toIntOrNull() ?: 1)).map { SavedGame.Seat("AI $it", false, deck.name, deck.file.path) },
            stateText, 3, System.currentTimeMillis(),
        ),
    )
    var last = ""
    var quiet = 0
    var attacked = false
    var undone = false
    var landPlayed = false
    var after = 0
    while (true) {
        Thread.sleep(300)
        val game = Engine.match.value ?: continue
        if (System.getenv("COMBAT_PHONE") == "1") game.passWhenStuck = true
        val s = game.state.value
        PromptHost.current.value?.let { pending ->
            log("dialog ${pending.prompt.javaClass.simpleName}")
            pending.answer(
                when (val p = pending.prompt) {
                    is Prompt.Message -> Unit
                    is Prompt.Options -> p.defaultOption
                    is Prompt.Input -> p.initial
                    is Prompt.Choose -> (0 until p.min.coerceAtLeast(0)).toList()
                    is Prompt.Order -> p.items.indices.toList()
                    is Prompt.Distribute -> p.initial
                },
            )
            return@let
        } ?: run {
            val me = s.me ?: return@run
            val ai = s.opponents.firstOrNull()
            val sig = "t${s.turn} ${s.phase} prompt='${s.prompt.message.take(80).replace('\n', ' ')}' pass=${s.prompt.passesPriority} myLife=${me.life} aiLife=${ai?.life} " +
                "mine=${me.battlefield.joinToString { it.name + it.gained + if (it.tapped) "(T)" else "" }} hand=${me.hand.map { it.name }} canUndo=${s.canUndo} blocks=${s.declaringBlocks} blockable=${s.blockableIds?.map { id -> me.battlefield.firstOrNull { it.id == id }?.name }}"
            if (sig != last) { log(sig); last = sig; quiet = 0 } else quiet++
            if (mode == "win" && s.gameOver != null) { log("GAME OVER ${s.gameOver}"); exitProcess(0) }
            if (undone) {
                val g = game.gameView?.game
                log("after: phase=${g?.phaseHandler?.phase} prio=${g?.phaseHandler?.priorityPlayer} blocks=${g?.combat?.let { c -> c.attackers.map { a -> c.getBlockers(a).map { it.name } } }}")
                if (mode == "endundo" && after == 6) { log("UNDO again"); game.undo() }
                if (++after > 14) { log("END"); exitProcess(0) }
                return@run
            }
            if (mode == "order" && !undone) {
                undone = true
                Thread {
                    val picked = game.order("Discard 3", "", 7, 7, (1..10).toList(), null, null, false, false).ordered()
                    log("ORDER-AS-PICK returned ${picked.size}: $picked")
                }.start()
                return@run
            }
            if (s.declaringBlocks) {
                val combat = s.combat
                val real = game.gameView?.game?.combat?.let { c -> c.attackers.map { a -> c.getBlockers(a).size } }
                val viewB = game.gameView?.combat?.let { c -> c.attackers.map { a -> "${c.getBlockers(a)?.size}/${c.getPlannedBlockers(a)?.size}" } }
                log("BLOCKERS DIALOG attackers=${combat?.attackers?.keys} blockers=${combat?.blockers} real=$real view=$viewB")
                if (quiet == 2 && combat != null && combat.blockers.values.all { it.isEmpty() }) {
                    val attacker = combat.attackers.keys.first()
                    val mineCreature = me.battlefield.first { it.isCreature && !it.tapped }
                    log("block ${mineCreature.name} -> $attacker")
                    game.tapCard(attacker); Thread.sleep(400); game.tapCard(mineCreature.id)
                } else if (quiet == 6) game.pressOk()
                return@run
            }
            if (mode == "block" && s.turn >= 5 && s.phase == forge.game.phase.PhaseType.MAIN2) { log("END myLife=${me.life}"); exitProcess(0) }
            if (quiet < 2) return@run
            when {
                s.phase == forge.game.phase.PhaseType.COMBAT_DECLARE_ATTACKERS && !s.prompt.passesPriority && !attacked -> {
                    me.battlefield.filter { !it.tapped && it.power != null }.forEach { game.tapCard(it.id); Thread.sleep(200) }
                    attacked = true
                    game.pressOk()
                }
                mode == "endundo" && s.phase == forge.game.phase.PhaseType.END_OF_TURN && s.prompt.passesPriority && s.activePlayerId != me.id -> {
                    log("UNDO at opponent's end step"); undone = true; game.undo()
                }
                mode == "blockundo" && s.phase == forge.game.phase.PhaseType.COMBAT_DECLARE_BLOCKERS && s.prompt.passesPriority && s.activePlayerId != me.id -> {
                    log("UNDO after blocking"); undone = true; game.undo()
                }
                mode == "combat" && s.phase == forge.game.phase.PhaseType.COMBAT_DECLARE_BLOCKERS && s.prompt.passesPriority -> {
                    log("UNDO at blockers"); undone = true; game.undo()
                }
                mode == "main2" && s.phase == forge.game.phase.PhaseType.MAIN2 && s.prompt.passesPriority && !landPlayed -> {
                    me.hand.firstOrNull()?.let { log("playing ${it.name}"); game.tapCard(it.id) }; landPlayed = true
                }
                mode == "tapmana" && s.phase == forge.game.phase.PhaseType.MAIN2 && s.prompt.passesPriority && !landPlayed -> {
                    // Tap a land for mana (no new prompt), then undo: combat damage must stay.
                    me.battlefield.firstOrNull { it.name == "Forest" && !it.tapped }?.let { log("tapping ${it.name} for mana"); game.tapCard(it.id) }
                    landPlayed = true
                }
                mode == "tapmana" && landPlayed && s.phase == forge.game.phase.PhaseType.MAIN2 -> {
                    log("UNDO after mana"); undone = true; game.undo()
                }
                mode == "main2" && landPlayed && s.phase == forge.game.phase.PhaseType.MAIN2 && s.prompt.passesPriority && s.canUndo -> {
                    log("UNDO in main2"); undone = true; game.undo()
                }
                s.prompt.okEnabled -> game.pressOk()
            }
        }
    }
}
