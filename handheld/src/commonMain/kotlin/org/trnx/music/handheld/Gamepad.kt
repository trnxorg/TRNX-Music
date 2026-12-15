package org.trnx.music.handheld

// Canonical Android key codes. Positions stay the same when the printed legends change.
// Measured on TG4070: the right, bottom, top and left buttons send 97, 96, 100, 99.
internal enum class PadKey(val code: Int, val caption: String) {
    East(97, "B"), South(96, "A"), North(100, "Y"), West(99, "X"),
    Left(21, "←"), Right(22, "→"), Up(19, "↑"), Down(20, "↓"),
    L1(102, "L1"), R1(103, "R1"), L2(104, "L2"), R2(105, "R2"),
    Select(109, "Select"), Start(108, "Start"), L3(106, "L3"), R3(107, "R3");

    val arrow get() = this in Left..Down

    companion object {
        fun fromCode(code: Int): PadKey? = entries.firstOrNull { it.code == code }
    }
}

internal enum class Command(val title: String, val default: PadKey, val browser: Boolean = false) {
    Play("Воспроизведение / пауза", PadKey.South),
    Like("Лайк", PadKey.East),
    Library("Медиатека", PadKey.West),
    Versions("Другие версии", PadKey.North),
    Previous("Предыдущий трек", PadKey.Left),
    Next("Следующий трек", PadKey.Right),
    Louder("Громче", PadKey.Up),
    Quieter("Тише", PadKey.Down),
    PreviousAlt("Предыдущий трек · дубль", PadKey.L1),
    NextAlt("Следующий трек · дубль", PadKey.R1),
    Rewind("Назад на 15 с", PadKey.L2),
    Forward("Вперёд на 15 с", PadKey.R2),
    Queue("Очередь", PadKey.Select),
    Settings("Настройки", PadKey.Start),

    Accept("Подтверждение", PadKey.South, true),
    Back("Назад", PadKey.East, true),
    PanelPlay("Воспроизведение / пауза", PadKey.West, true),
    Collapse("Свернуть медиатеку", PadKey.North, true),
    PanelPrevious("Предыдущий трек", PadKey.L1, true),
    PanelNext("Следующий трек", PadKey.R1, true),
    PageUp("Страница вверх", PadKey.L2, true),
    PageDown("Страница вниз", PadKey.R2, true),
    PanelQueue("Очередь", PadKey.Select, true),
    PanelSettings("Настройки", PadKey.Start, true);

    val skipDirection get() = when (this) {
        Previous, PreviousAlt, PanelPrevious -> -1
        Next, NextAlt, PanelNext -> 1
        else -> 0
    }
}

internal data class Controls(
    val hints: Boolean = true,
    val swapAB: Boolean = false,
    val swapXY: Boolean = false,
    val holdSeek: Boolean = true,
    val speed: Int = 1,
    val lockedVolume: Boolean = false,
    private val assignments: Map<Command, PadKey> = emptyMap(),
) {
    fun key(command: Command) = assignments[command] ?: command.default
    fun action(key: PadKey, browser: Boolean) =
        Command.entries.firstOrNull { it.browser == browser && key(it) == key }

    fun label(key: PadKey) = when (key) {
        PadKey.East -> if (swapAB) "A" else "B"
        PadKey.South -> if (swapAB) "B" else "A"
        PadKey.North -> if (swapXY) "X" else "Y"
        PadKey.West -> if (swapXY) "Y" else "X"
        else -> key.caption
    }

    // Presets change both legends and default bindings. The individual label switches never rebind.
    fun preset(nintendo: Boolean): Controls {
        val standard = copy(swapAB = nintendo, swapXY = nintendo, assignments = emptyMap())
        return if (!nintendo) standard else standard
            .bind(Command.Play, PadKey.East).bind(Command.Library, PadKey.North)
            .bind(Command.Accept, PadKey.East).bind(Command.PanelPlay, PadKey.North)
    }

    fun label(command: Command) = label(key(command))

    fun bind(command: Command, newKey: PadKey): Controls {
        if (command.browser && newKey.arrow) return this
        val oldKey = key(command)
        if (oldKey == newKey) return this
        val changes = assignments.toMutableMap()
        action(newKey, command.browser)?.let { changes[it] = oldKey }
        changes[command] = newKey
        return copy(assignments = changes.filter { it.key.default != it.value })
    }

    fun swapConfirmAndBack() = bind(Command.Accept, key(Command.Back))
        .bind(Command.Play, key(Command.Like))

    fun resetKeys() = copy(assignments = emptyMap())

    // Only overrides are stored. Validate each context as a whole so a partial config
    // can't leave a duplicate key or make Back unreachable.
    fun encode(): String = buildList {
        if (!hints) add("hide")
        if (swapAB) add("ab")
        if (swapXY) add("xy")
        if (!holdSeek) add("tap")
        if (speed == 2) add("fast")
        if (lockedVolume) add("lock")
        for ((cmd, key) in assignments) add("${cmd.name}=${key.code}")
    }.joinToString(",")

    companion object {
        fun decode(value: String?): Controls {
            val tokens = value.orEmpty().split(',')
            val overrides = mutableMapOf<Command, PadKey>()
            for (token in tokens) {
                val code = token.substringAfter('=', "").toIntOrNull() ?: continue
                val cmd = Command.entries.find { it.name == token.substringBefore('=') } ?: continue
                overrides[cmd] = PadKey.fromCode(code) ?: continue
            }
            for (browser in listOf(true, false)) {
                val commands = Command.entries.filter { it.browser == browser }
                val keys = commands.map { overrides[it] ?: it.default }
                if (keys.distinct().size != keys.size || browser && keys.any { it.arrow }) {
                    commands.forEach { overrides.remove(it) }
                }
            }
            return Controls("hide" !in tokens, "ab" in tokens, "xy" in tokens,
                "tap" !in tokens, if ("fast" in tokens) 2 else 1, "lock" in tokens, overrides)
        }
    }
}

internal const val HOLD_MS = 350L

internal data class TrackPosition(val id: String?, val position: Long, val duration: Long)

internal sealed interface SkipResult {
    data class Jump(val direction: Int) : SkipResult
    data class Seek(val millis: Long) : SkipResult
}

// Preview never touches the audio engine. The original track is checked again on key-up.
internal class SkipPress(
    private val start: TrackPosition,
    private val direction: Int,
    private val controls: Controls,
) {
    fun preview(elapsed: Long): Long? {
        if (!controls.holdSeek || elapsed < HOLD_MS || start.duration <= 0) return null
        val held = elapsed - HOLD_MS
        val offset = held.coerceAtMost(2000) * 10 +
            (held - 2000).coerceIn(0, 3000) * 30 + (held - 5000).coerceAtLeast(0) * 90
        return (start.position + direction * offset * controls.speed).coerceIn(0, start.duration)
    }

    fun release(elapsed: Long, trackId: String?): SkipResult? = when {
        start.id != trackId -> null
        elapsed < HOLD_MS || !controls.holdSeek -> SkipResult.Jump(direction)
        else -> preview(elapsed)?.let { SkipResult.Seek(it) }
    }
}

// A held confirm belongs to the original row, even if a popup or a new row gets focus.
internal class TrackConfirm(private val focusedMenu: () -> (() -> Unit)?) {
    private var target: (() -> Unit)? = null
    private var opened = false
    val pending get() = target != null

    fun begin(): Boolean {
        target = focusedMenu()
        opened = false
        return target != null
    }

    fun hold() {
        val menu = target ?: return
        if (!opened && menu === focusedMenu()) {
            opened = true
            menu()
        }
    }

    fun release(): Boolean {
        val tap = !opened && target != null && target === focusedMenu()
        cancel()
        return tap
    }

    fun cancel() {
        target = null
        opened = false
    }
}
