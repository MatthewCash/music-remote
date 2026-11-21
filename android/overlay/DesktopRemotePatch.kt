package app.morphe.patches.music.interaction.jam

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patches.music.misc.settings.PreferenceScreen
import app.morphe.patches.music.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import app.morphe.patches.music.shared.MusicActivityOnCreateFingerprint
import app.morphe.patches.shared.misc.settings.preference.NonInteractivePreference
import app.morphe.patches.shared.misc.settings.preference.PreferenceScreenPreference
import app.morphe.util.ResourceGroup
import app.morphe.util.copyResources

// Captured by the Jam dependency before its native bridges change the ABI.
// This does not install any desktop hooks unless Desktop remote is selected.
internal lateinit var desktopRemoteQueueAbi: JamQueueAbi

private val desktopRemoteResources = resourcePatch {
    dependsOn(jamQueueSharingPatch)
    execute {
        // The optional custom lyrics renderer uses these icons even when the
        // separate copy-link and romanization patches are not selected.
        copyResources("copyvideolinkbutton", ResourceGroup("drawable", "morphe_yt_copy_bold.xml"))
        copyResources("romanisationbutton", ResourceGroup("drawable", "morphe_yt_romanize.xml"))
        // Remote mode has only a top-bar switch, not Jam's extra bottom-sheet UI.
        document("res/layout/player_bottom_sheet.xml").use { doc ->
            val nodes = doc.getElementsByTagName("app.morphe.extension.music.patches.jam.JamBar")
            while (nodes.length > 0) nodes.item(0).let { it.parentNode.removeChild(it) }
        }
        document("AndroidManifest.xml").use { doc ->
            val app = doc.getElementsByTagName("application").item(0) as org.w3c.dom.Element
            app.appendChild(doc.createElement("service").apply {
                setAttribute("android:name", "app.morphe.extension.music.patches.jam.DesktopRemoteService")
                setAttribute("android:exported", "false")
                setAttribute("android:foregroundServiceType", "connectedDevice")
            })
            app.appendChild(doc.createElement("activity").apply {
                setAttribute("android:name", "app.morphe.extension.music.patches.jam.RemotePairingActivity")
                setAttribute("android:exported", "false")
                setAttribute("android:theme", "@android:style/Theme.Material.Light.NoActionBar")
            })
            doc.documentElement.appendChild(doc.createElement("uses-feature").apply {
                setAttribute("android:name", "android.hardware.camera")
                setAttribute("android:required", "false")
            })
            listOf("android.permission.INTERNET", "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE", "android.permission.CHANGE_NETWORK_STATE",
                "android.permission.CAMERA").forEach { permission ->
                val existing = doc.getElementsByTagName("uses-permission")
                if ((0 until existing.length).none { (existing.item(it) as org.w3c.dom.Element).getAttribute("android:name") == permission }) {
                    doc.documentElement.appendChild(doc.createElement("uses-permission").apply { setAttribute("android:name", permission) })
                }
            }
        }
        document("res/values/strings.xml").use { doc ->
            mapOf(
                "morphe_music_desktop_remote_title" to "Desktop remote",
                "morphe_music_desktop_remote_summary" to "Use this phone to control a shared desktop session.",
                "morphe_music_desktop_remote_config_title" to "Connection settings",
                "morphe_music_desktop_remote_config_summary" to "Scan the PC pairing QR or enter its address and token. No audio streaming.",
            ).forEach { (key, value) ->
                doc.documentElement.appendChild(doc.createElement("string").apply {
                    setAttribute("name", key)
                    textContent = value
                })
            }
        }
    }
}

@Suppress("unused")
val desktopRemotePatch = bytecodePatch(
    name = "Desktop remote",
    description = "Use native YouTube Music controls as a desktop remote. Commands and queue state only; no audio streaming. Tablet split layout is optional and selected separately.",
    default = false,
) {
    dependsOn(desktopRemoteResources, autoLyricsResources)
    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC)
    execute {
        installRemoteNativeUi(desktopRemoteQueueAbi)
        installRemoteLyrics()
        installAutoLyrics()
        MusicActivityOnCreateFingerprint.method.addInstructions(
            0,
            "invoke-static/range {p0 .. p0}, Lapp/morphe/extension/music/patches/jam/DesktopRemote;->install(Landroid/app/Activity;)V",
        )
        PreferenceScreen.PLAYER.addPreferences(
            PreferenceScreenPreference(
                key = "morphe_music_desktop_remote",
                preferences = setOf(NonInteractivePreference(
                    key = "morphe_music_desktop_remote_config",
                    tag = "app.morphe.extension.music.patches.jam.DesktopRemotePreference",
                    selectable = true,
                )),
            ),
        )
    }
}
