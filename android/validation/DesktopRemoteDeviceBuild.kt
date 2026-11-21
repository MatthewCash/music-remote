package app.morphe.patches.music.interaction.jam

import app.morphe.patcher.Patcher
import app.morphe.patcher.PatcherConfig
import app.morphe.patcher.apk.ApkUtils.applyTo
import app.morphe.patcher.dex.SdkDexVerifier
import app.morphe.patcher.util.getReference
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.Patch
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import app.morphe.patches.all.misc.clone.cloneAppPatch
import app.morphe.patches.music.ad.hideAdsPatch
import app.morphe.patches.music.layout.lyrics.lyricsPatch
import app.morphe.patches.music.misc.backgroundplayback.backgroundPlaybackPatch
import app.morphe.patches.music.misc.gms.gmsCoreSupportPatch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files

/** Builds an isolated test APK; never modifies or installs anything on a connected device. */
fun main(arguments: Array<String>) {
    require(arguments.size in 1..3) { "Usage: <original-ytm.apk> [unsigned-output.apk] [neither|layout|remote|both|jam|car|integrated]" }
    val input = File(arguments[0]).canonicalFile
    require(input.isFile) { "Original APK does not exist: $input" }
    val output = arguments.getOrNull(1)?.let { File(it).canonicalFile }
    val features = arguments.getOrNull(2) ?: "both"
    require(features in setOf("neither", "layout", "remote", "both", "jam", "car", "integrated")) { "Unknown features: $features" }
    val layout = features in setOf("layout", "both", "car", "integrated")
    val remote = features in setOf("remote", "both", "integrated")
    val car = features in setOf("car", "integrated")
    val sdk = File(System.getenv("ANDROID_HOME") ?: error("ANDROID_HOME required"))
    cloneAppPatch.options["packageName"] = "app.morphe.remote.music"
    val workspace = Files.createTempDirectory("desktop-remote-validation").toFile()
    Patcher(PatcherConfig(input, workspace, verifier = SdkDexVerifier(sdk))).use { patcher ->
        // The isolated device app must exercise the same Morphe lyrics panel as
        // the main patched app; native YouTube Music lyrics are not a valid proxy.
        val selected = mutableSetOf<Patch<*>>(gmsCoreSupportPatch, hideAdsPatch, backgroundPlaybackPatch, lyricsPatch)
        if (layout) selected += tabletSplitLayoutPatch
        if (remote) selected += desktopRemotePatch
        if (features == "jam") selected += jamQueueSharingPatch
        if (car) selected += carAutoSavePatch
        val verifySelection = bytecodePatch {
            dependsOn(*selected.toTypedArray())
            execute {
                val watch = mutableClassDefBy("Lcom/google/android/apps/youtube/music/watchpage/ui/WatchWhileLayout;")
                check(watch.methods.any { it.name == "patch_remoteOriginalLayout" } == layout) {
                    "Split layout hooks do not match selection: $features"
                }
                val autoLyricsHooks = watch.methods.sumOf { method ->
                    method.implementation?.instructions.orEmpty().count {
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == "Lapp/morphe/extension/music/patches/jam/AutoLyrics;" &&
                                ref.name == "onMeasure"
                        } == true
                    }
                }
                check((autoLyricsHooks == 1) == (layout || remote)) {
                    "Auto-open lyrics hook does not match selection: $features"
                }
                val activity = mutableClassDefBy("Lcom/google/android/apps/youtube/music/activities/MusicActivity;")
                val installsRemote = activity.methods.any { method ->
                    method.implementation?.instructions?.any {
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass == "Lapp/morphe/extension/music/patches/jam/DesktopRemote;" && ref.name == "install"
                        } == true
                    } == true
                }
                check(installsRemote == remote) { "Desktop startup does not match selection: $features" }
                fun calls(owner: String, method: String) = mutableClassDefBy(owner).methods.sumOf { m ->
                    m.implementation?.instructions.orEmpty().count {
                        it.getReference<MethodReference>()?.let { ref ->
                            ref.definingClass.startsWith("Lapp/morphe/extension/music/patches/jam/Car") && ref.name == method
                        } == true
                    }
                }
                val expectedHistoryHooks = if (car) 1 else 0
                check(calls("Lapua;", "rememberBrowseClient") == expectedHistoryHooks)
                check(calls(activity.type, "onMusicResume") == expectedHistoryHooks)
                check(mutableClassDefBy("Lods;").methods.any { it.name.startsWith("patch_remoteLocalPersistence_") } == remote) {
                    "Desktop presentation hooks do not match selection: $features"
                }
                println("Verified independent patch selection: $features")
            }
        }
        patcher += setOf(verifySelection)
        runBlocking {
            patcher().collect { result ->
                result.exception?.let { throw it }
                println("Applied: ${result.patch.name}")
            }
        }
        val result = patcher.get()
        if (output != null) {
            output.parentFile.mkdirs()
            result.applyTo(output)
            println("Unsigned isolated test APK: $output")
        } else println("Desktop remote patch applied and DEX verified: $workspace")
    }
}
