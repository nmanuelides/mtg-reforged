package io.github.nmanuelides.mtgreforged

import io.github.nmanuelides.mtgreforged.engine.Engine
import io.github.nmanuelides.mtgreforged.engine.Online
import io.github.nmanuelides.mtgreforged.engine.Prompt
import io.github.nmanuelides.mtgreforged.engine.PromptHost
import io.github.nmanuelides.mtgreforged.platform.DesktopContext
import forge.gamemodes.match.LobbySlotType
import kotlin.system.exitProcess

/**
 * Headless LAN check: `--net-test host [humans]` opens a lobby, waits for `humans - 1` guests
 * (`--net-test guest`), fills the rest with AI and plays automatically, answering every prompt
 * with its default. Exits 0 once the game reaches turn [TARGET_TURN] on this device, 1 if it
 * stalls (nothing changes for [STALL_MS]).
 */
private val TARGET_TURN = System.getenv("NET_TURNS")?.toIntOrNull() ?: 4
private const val STALL_MS = 45_000L

fun netTest(context: DesktopContext, args: List<String>): Nothing {
    val role = args.getOrNull(0) ?: "host"
    val humans = args.getOrNull(1)?.toIntOrNull() ?: 2
    fun log(msg: String) = println("[NET-$role] $msg").also { System.out.flush() }
    Engine.start(context)
    while (Engine.status.value != Engine.Status.Ready) {
        if (Engine.status.value is Engine.Status.Failed) { log("boot failed"); exitProcess(2) }
        Thread.sleep(200)
    }
    // Whatever the engine asks in a dialog gets its default answer, from the lobby on.
    Thread({
        while (true) {
            Thread.sleep(150)
            val pending = PromptHost.current.value ?: continue
            log("dialog ${pending.prompt.javaClass.simpleName}: ${pending.prompt.title} ${(pending.prompt as? Prompt.Options)?.message?.take(80)}")
            pending.answer(
                when (val p = pending.prompt) {
                    is Prompt.Message -> Unit
                    is Prompt.Options -> if (System.getenv("NET_DENY") == "1" && p.message.contains("wants to undo")) 1 else p.defaultOption
                    is Prompt.Input -> p.initial
                    is Prompt.Choose -> (0 until p.min.coerceAtLeast(0)).toList()
                    is Prompt.Order -> p.items.indices.toList()
                    is Prompt.Distribute -> p.initial
                },
            )
            Thread.sleep(300)
        }
    }, "net-test dialogs").apply { isDaemon = true }.start()
    Thread({ Thread.sleep(8 * 60_000L); log("TIMEOUT"); exitProcess(3) }, "net-test timeout").apply { isDaemon = true }.start()
    val format = Engine.Format.Commander
    val deck = Engine.loadDeck(Engine.decks(format).first())
    if (role == "host") {
        Online.host(format, "Host")
        log("hosting on ${Online.lobby.value?.addresses}")
        while (Online.lobby.value!!.seats.count { it.kind == LobbySlotType.REMOTE } < humans - 1) Thread.sleep(200)
        while (Online.lobby.value!!.seats.size < 4) Online.addSeat()
        Online.lobby.value!!.seats.filter { it.kind == LobbySlotType.OPEN }.forEach {
            Online.setAi(it.index, Engine.loadDeck(Engine.decks(format)[it.index % Engine.decks(format).size]))
        }
        Online.chooseDeck(deck)
        Online.setReady(true)
        while (!Online.lobby.value!!.seats.all { it.ready }) Thread.sleep(200)
        log("seats: ${Online.lobby.value!!.seats.map { "${it.name}/${it.kind}" }}")
        Online.start()
    } else {
        Online.join("127.0.0.1", format, "Guest${ProcessHandle.current().pid() % 100}")
        while (Online.lobby.value?.seats.orEmpty().none { it.mine }) {
            Online.lobby.value?.error?.let { log("join error: $it"); exitProcess(2) }
            Thread.sleep(200)
        }
        Online.chooseDeck(deck)
        Thread.sleep(500)
        Online.setReady(true)
        log("joined, ready")
    }

    var undoTried = false
    var attackTurn = -1
    var latTries = 0
    var manaTries = 0
    var lastChange = System.currentTimeMillis()
    var last = ""
    while (true) {
        Thread.sleep(300)
        val game = Engine.match.value ?: continue
        val s = game.state.value
        val pending = PromptHost.current.value
        val sig = "t${s.turn} ${s.phase} active=${s.activePlayerId} prompt='${s.prompt.message.take(90).replace('\n', ' ')}' ok=${s.prompt.okEnabled}/${s.prompt.okLabel} " +
            "cancel=${s.prompt.cancelEnabled} players=${s.choosablePlayerIds} dialog=${pending?.prompt?.javaClass?.simpleName}"
        if (sig != last) { log(sig); last = sig; lastChange = System.currentTimeMillis() }
        if (s.gameOver != null) { log("game over: ${s.gameOver}"); exitProcess(0) }
        if (s.turn >= TARGET_TURN) { log("PASS reached turn ${s.turn}"); exitProcess(0) }
        if (System.currentTimeMillis() - lastChange > STALL_MS) { log("STALLED at: $sig")
            Thread.getAllStackTraces().forEach { (t, st) ->
                if (st.any { it.className.startsWith("forge") || it.className.contains("mtgreforged") })
                    println("THREAD ${t.name} ${t.state}\n" + st.take(28).joinToString("\n") { "    at $it" })
            }
            exitProcess(1) }
        val myLand = s.me?.hand?.firstOrNull { it.isLand }
        val boardLand = s.me?.battlefield?.firstOrNull { it.isLand && !it.tapped }
        when {
            pending != null -> {}
            role == "guest" && System.getenv("NET_LAT") == "1" && manaTries < 2 && boardLand != null && s.prompt.okEnabled &&
                s.prompt.message.contains("precombat") && s.prompt.message.contains("Guest") -> {
                manaTries++
                val t0 = System.currentTimeMillis()
                game.tapCard(boardLand.id)
                while (System.currentTimeMillis() - t0 < 8000 &&
                    game.state.value.me?.battlefield?.firstOrNull { it.id == boardLand.id }?.tapped != true) Thread.sleep(5)
                log("LATENCY mana ${boardLand.name}: ${System.currentTimeMillis() - t0} ms")
                lastChange = System.currentTimeMillis()
            }
            role == "guest" && System.getenv("NET_LAT") == "1" && latTries < 1 && s.prompt.okEnabled && s.prompt.message.contains("precombat") &&
                myLand != null && s.prompt.message.contains("Guest") -> {
                latTries++
                val t0 = System.currentTimeMillis()
                game.tapCard(myLand.id)
                while (System.currentTimeMillis() - t0 < 8000 &&
                    game.state.value.me?.battlefield?.none { it.id == myLand.id } != false) Thread.sleep(5)
                log("LATENCY play ${myLand.name}: ${System.currentTimeMillis() - t0} ms")
                lastChange = System.currentTimeMillis()
            }
            role == "host" && System.getenv("NET_UNDO") == "1" && !undoTried && s.canUndo && s.turn >= 2 -> {
                undoTried = true
                log("UNDO asked at $sig")
                game.undo()
                Thread.sleep(1500)
            }
            System.getenv("NET_ATTACK") == "1" && s.prompt.message.startsWith("Select creatures to attack") &&
                attackTurn != s.turn && s.me?.battlefield?.any { it.isCreature && !it.tapped && !it.sick } == true -> {
                attackTurn = s.turn
                s.me!!.battlefield.filter { it.isCreature && !it.tapped && !it.sick }.forEach { game.tapCard(it.id); Thread.sleep(300) }
                log("ATTACKING")
            }
            s.choosablePlayerIds.isNotEmpty() -> game.tapPlayer(s.me?.id?.takeIf { it in s.choosablePlayerIds } ?: s.choosablePlayerIds.first())
            s.prompt.okEnabled -> game.pressOk()
            s.prompt.cancelEnabled -> game.pressCancel()
        }
    }
}
