package eva.settings

import eva.theme.Themes
import eva.theme.normalizeName
import gokotlin.GoTags
import gokotlin.fs.mkdirAll
import gokotlin.fs.readTextOrNull
import gokotlin.fs.writeAtomic
import gokotlin.json.decodeJson
import gokotlin.json.toJsonIndented
import go.os.userConfigDir
import go.path.filepath.join
import go.path.filepath.dir

/** A layout preset: which arrangement of panels the main screen uses. */
enum class LayoutPreset(val id: String, val label: String) {
    FULL("full", "FULL HUD"),
    PROCESS("process", "PROCESS FOCUS"),
    MINIMAL("minimal", "MINIMAL");

    companion object {
        /** The preset with id or label [id] (case and separators ignored). */
        fun byId(id: String): LayoutPreset? {
            val key = normalizeName(id)
            for (p in values()) if (p.id == key || normalizeName(p.label) == key) return p
            return null
        }
    }
}

/** The panels that can be hidden. */
enum class PanelId(val id: String, val label: String) {
    CPU("cpu", "CPU // REACTOR CORE"),
    MEMORY("memory", "MEMORY // SYNC MATRIX"),
    DISK("disk", "STORAGE // CAPACITY"),
    NETWORK("network", "NETWORK // UPLINK"),
    PROCESSES("processes", "PROCESS TABLE"),
    STATUS("status", "SYSTEM // STATUS"),
}

/** Which panels are shown. JSON keys are the property names. */
@GoTags("json")
data class Panels(
    var cpu: Boolean = true,
    var memory: Boolean = true,
    var disk: Boolean = true,
    var network: Boolean = true,
    var processes: Boolean = true,
    var status: Boolean = true,
) {
    fun isOn(p: PanelId): Boolean = when (p) {
        PanelId.CPU -> cpu
        PanelId.MEMORY -> memory
        PanelId.DISK -> disk
        PanelId.NETWORK -> network
        PanelId.PROCESSES -> processes
        PanelId.STATUS -> status
    }

    fun toggled(p: PanelId): Panels = when (p) {
        PanelId.CPU -> copy(cpu = !cpu)
        PanelId.MEMORY -> copy(memory = !memory)
        PanelId.DISK -> copy(disk = !disk)
        PanelId.NETWORK -> copy(network = !network)
        PanelId.PROCESSES -> copy(processes = !processes)
        PanelId.STATUS -> copy(status = !status)
    }
}

/** The refresh rates offered in the settings overlay (milliseconds). */
val REFRESH_STEPS: List<Int> = listOf(250, 500, 1000, 2000, 5000)

/** Everything the user can change, persisted as JSON. Decode targets need `var`s with defaults. */
@GoTags("json")
data class Settings(
    var theme: String = "default",
    var refreshMs: Int = 1000,
    var layout: String = "full",
    var panels: Panels? = Panels(),
    /** Split ratios by split id (0.1..0.9). */
    var splits: Map<String, Double> = emptyMap(),
) {
    val preset: LayoutPreset get() = LayoutPreset.byId(layout) ?: LayoutPreset.FULL

    val panelsOrDefault: Panels get() = panels ?: Panels()

    fun split(id: String, default: Double): Double = splits[id] ?: default
}

/**
 * A copy with every value valid: a known theme, a refresh rate from [REFRESH_STEPS] (the nearest),
 * a known layout, panels present, split ratios in 0.1..0.9 (NaN and others dropped).
 * A hand-edited file can never make the app misbehave.
 */
fun Settings.normalized(): Settings {
    val t = Themes.byName(theme)?.name ?: Themes.nominal.name
    var best = REFRESH_STEPS[0]
    for (s in REFRESH_STEPS) {
        if (absI(s - refreshMs) < absI(best - refreshMs)) best = s
    }
    val l = (LayoutPreset.byId(layout) ?: LayoutPreset.FULL).id
    val sp = mutableMapOf<String, Double>()
    for (k in splits.keys.sorted()) {
        val v = splits[k] ?: continue
        if (v.isNaN() || v.isInfinite()) continue
        sp[k] = if (v < 0.1) 0.1 else if (v > 0.9) 0.9 else v
    }
    return Settings(theme = t, refreshMs = best, layout = l, panels = panels ?: Panels(), splits = sp)
}

private fun absI(v: Int): Int = if (v < 0) -v else v

/** Settings as JSON text (stable key order: encoding/json sorts map keys and keeps struct field order). */
fun Settings.toJsonText(): String = toJsonIndented()

/** Parses settings JSON; missing keys keep their defaults, the result is normalised. Throws on malformed JSON. */
fun parseSettings(text: String): Settings = text.decodeJson(Settings()).normalized()

/** Where the settings live: `$XDG_CONFIG_HOME/eva-absolute-monitor/settings.json` (`~/.config/...`). */
fun defaultSettingsPath(): String = join(userConfigDir(), "eva-absolute-monitor", "settings.json")

/** Where the settings were when the program had its former name. The file there is read, never changed. */
fun formerSettingsPath(): String = join(userConfigDir(), "eva-ui-task-manager", "settings.json")

/**
 * The settings in [path]; while that file is missing, those in [former]. Defaults when both are missing, or the file is
 * unreadable or broken (the reason is in [onError]). Settings are only ever written to [path].
 */
fun loadSettings(path: String, former: String? = null, onError: (String) -> Unit = {}): Settings {
    return try {
        val text = readTextOrNull(path) ?: former?.let { readTextOrNull(it) } ?: return Settings().normalized()
        parseSettings(text)
    } catch (e: Exception) {
        onError("settings: " + (e.message ?: "unreadable") + "; using defaults")
        Settings().normalized()
    }
}

/** Writes [s] to [path] atomically (temp file + rename), creating the directory. */
fun saveSettings(path: String, s: Settings) {
    mkdirAll(dir(path))
    val text = s.normalized().toJsonText() + "\n"
    writeAtomic(path) { writeString(text) }
}
