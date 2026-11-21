package app.morphe.patches.music.interaction.jam

import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.Compatibility
import app.morphe.patches.music.misc.extension.sharedExtensionPatch
import app.morphe.patches.music.misc.settings.settingsPatch
import app.morphe.patches.music.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC

/** Presentation only: no Jam hooks, desktop listener, or remote controls. */
@Suppress("unused")
val tabletSplitLayoutPatch = bytecodePatch(
    name = "Tablet split layout",
    description = "Keeps native browsing beside the player, queue, and lyrics in tablet-sized windows. Works with local playback or Desktop remote.",
    default = false,
) {
    dependsOn(sharedExtensionPatch, settingsPatch, autoLyricsResources)
    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC.let { app -> Compatibility(
        packageName = requireNotNull(app.packageName),
        name = requireNotNull(app.name),
        apkFileType = app.apkFileType,
        appIconColor = app.appIconColor,
        signatures = app.signatures,
        targets = app.targets.filter { it.version == "9.20.53" },
    ) })
    execute {
        installRemoteLayout()
        installAutoLyrics()
    }
}
