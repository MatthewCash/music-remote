package app.morphe.patches.music.interaction.jam

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patches.music.misc.settings.PreferenceScreen
import app.morphe.patches.shared.misc.settings.preference.SwitchPreference
import app.morphe.util.getMutableMethod

private const val AUTO_LYRICS = "Lapp/morphe/extension/music/patches/jam/AutoLyrics;"
private const val WATCH_WHILE_LAYOUT = "Lcom/google/android/apps/youtube/music/watchpage/ui/WatchWhileLayout;"

internal val autoLyricsResources = resourcePatch {
    execute {
        document("res/values/strings.xml").use { doc ->
            mapOf(
                "morphe_music_lyrics_auto_open_title" to "Auto-open lyrics",
                "morphe_music_lyrics_auto_open_summary" to
                    "Open the lyrics panel automatically on the player screen and in split screen.",
            ).forEach { (key, value) ->
                val existing = doc.getElementsByTagName("string")
                if ((0 until existing.length).none {
                        (existing.item(it) as org.w3c.dom.Element).getAttribute("name") == key
                    }) {
                    doc.documentElement.appendChild(doc.createElement("string").apply {
                        setAttribute("name", key)
                        textContent = value
                    })
                }
            }
        }
    }
}

private var autoLyricsInstalled = false

/**
 * Adds the Lyrics settings switch and hooks the watch page entry. Shared by the
 * Desktop remote and Tablet split layout patches so either selection exposes it.
 */
internal fun BytecodePatchContext.installAutoLyrics() {
    if (autoLyricsInstalled) return
    autoLyricsInstalled = true
    PreferenceScreen.LYRICS.addPreferences(
        SwitchPreference(key = "morphe_music_lyrics_auto_open", summary = true),
    )
    val watch = classDefBy(WATCH_WHILE_LAYOUT)
    val onMeasure = watch.methods.singleOrNull {
        it.name == "onMeasure" && it.parameterTypes.map { type -> type.toString() } == listOf("I", "I")
    } ?: throw IllegalStateException("WatchWhileLayout.onMeasure changed")
    onMeasure.getMutableMethod().addInstructions(
        0,
        "invoke-static {p0, p1, p2}, $AUTO_LYRICS->onMeasure(Ljava/lang/Object;II)V",
    )
}
