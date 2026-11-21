package app.morphe.patches.music.interaction.jam

import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import com.android.tools.smali.dexlib2.Opcode
import app.morphe.patches.shared.MediaSessionSetMetadataFingerprint
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import app.morphe.patches.music.misc.settings.settingsPatch
import app.morphe.patcher.patch.Compatibility
import app.morphe.patches.music.interaction.downloads.downloadsPatch
import app.morphe.patches.music.interaction.downloads.CommandResolverFingerprint
import app.morphe.patches.music.misc.settings.PreferenceScreen
import app.morphe.patches.music.shared.Constants.COMPATIBILITY_YOUTUBE_MUSIC
import app.morphe.patches.shared.misc.settings.preference.NonInteractivePreference
import org.w3c.dom.Element

private val carResources = resourcePatch {
    dependsOn(settingsPatch)
    execute {
        val prefix = "app.morphe.extension.music.patches.jam.CarAutoSaveActivity"
        document("AndroidManifest.xml").use { doc ->
            val app = doc.getElementsByTagName("application").item(0) as Element
            val permissions = doc.getElementsByTagName("uses-permission")
            if ((0 until permissions.length).none { (permissions.item(it) as Element).getAttribute("android:name") == "android.permission.RECEIVE_BOOT_COMPLETED" }) {
                app.parentNode.insertBefore(doc.createElement("uses-permission").apply {
                    setAttribute("android:name", "android.permission.RECEIVE_BOOT_COMPLETED")
                }, app)
            }
            app.appendChild(doc.createElement("activity").apply {
                setAttribute("android:name", prefix)
                setAttribute("android:exported", "false")
                setAttribute("android:theme", "@android:style/Theme.Material.NoActionBar")
            })
            app.appendChild(doc.createElement("service").apply {
                setAttribute("android:name", "$prefix\$DownloadJob")
                setAttribute("android:permission", "android.permission.BIND_JOB_SERVICE")
                setAttribute("android:exported", "false")
            })
        }
        document("res/values/strings.xml").use { doc ->
            doc.documentElement.appendChild(doc.createElement("string").apply {
                setAttribute("name", "morphe_car_auto_save_status_title")
                textContent = "Auto-save status"
            })
        }
        PreferenceScreen.PLAYER.addPreferences(NonInteractivePreference(
            key = "morphe_car_auto_save_status",
            summaryKey = null,
            tag = "app.morphe.extension.music.patches.jam.CarAutoSavePreference",
            selectable = true,
        ))
    }
}

@Suppress("unused")
val carAutoSavePatch = bytecodePatch(
    name = "Car auto-save",
    description = "Automatically fills Morphe Downloads from account watch history, including on metered networks.",
    default = false,
) {
    dependsOn(downloadsPatch, carResources)
    compatibleWith(COMPATIBILITY_YOUTUBE_MUSIC.let { app -> Compatibility(
        packageName = requireNotNull(app.packageName), name = requireNotNull(app.name),
        apkFileType = app.apkFileType, appIconColor = app.appIconColor, signatures = app.signatures,
        targets = app.targets.filter { it.version == "9.20.53" },
    ) })
    execute {
        val hook = "Lapp/morphe/extension/music/patches/jam/CarAccountHistory;"
        val native = "Lapp/morphe/extension/music/patches/jam/CarNativeHome;"
        val filePlayer = mutableClassDefBy("Laufm;")
        val source = filePlayer.methods.single { it.name == "I" && it.parameterTypes.map { p -> p.toString() } ==
            listOf("Landroid/content/Context;", "Landroid/net/Uri;", "Ljava/util/Map;", "Lapif;") }
        source.addInstructions(source.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID }, """
            invoke-static/range {p0 .. p2}, $native->captureLocalClock(Ljava/lang/Object;Landroid/content/Context;Landroid/net/Uri;)V
        """)
        filePlayer.methods.single { it.name == "onPrepared" }.addInstructions(0,
            "invoke-static/range {p0 .. p1}, $native->prepareLocalClock(Ljava/lang/Object;Landroid/media/MediaPlayer;)V")
        filePlayer.methods.single { it.name == "G" && it.parameterTypes.isEmpty() }.addInstructions(0,
            "invoke-static/range {p0 .. p0}, $native->releaseLocalClock(Ljava/lang/Object;)V")
        val metadata = MediaSessionSetMetadataFingerprint
        metadata.clearMatch()
        val index = metadata.instructionMatches.last().index
        val media = metadata.method.getInstruction<FiveRegisterInstruction>(index).registerD
        metadata.method.addInstructions(index, """
            invoke-static/range {v$media .. v$media}, $native->enrichMetadata(Landroid/media/MediaMetadata;)Landroid/media/MediaMetadata;
            move-result-object v$media
        """)
        mutableClassDefBy("Lcom/google/android/apps/youtube/music/watchpage/ui/WatchWhileLayout;").methods
            .single { it.name == "onMeasure" && it.parameterTypes.map { p -> p.toString() } == listOf("I", "I") }
            .addInstructions(0, "invoke-static/range {p0 .. p0}, $native->lyricsControl(Ljava/lang/Object;)V")
        val actionRenderer = mutableClassDefBy("Lrmt;")
        mutableClassDefBy("Lbacs;").methods.filter { it.name == "<init>" }.forEach { constructor ->
            constructor.addInstructions(constructor.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID },
                "invoke-static/range {p0 .. p0}, $native->captureWatchNext(Ljava/lang/Object;)V")
        }
        actionRenderer.methods.filter { it.name == "<init>" }.forEach { constructor ->
            constructor.addInstructions(constructor.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID },
                "invoke-static/range {p0 .. p0}, $native->rememberNativeRenderer(Ljava/lang/Object;)V")
        }
        actionRenderer.methods
            .single { it.name == "b" && it.parameterTypes.map { p -> p.toString() } == listOf("Lbqkt;", "Z") }
            .addInstructions(0, "invoke-static/range {p0 .. p1}, $native->nativeActions(Ljava/lang/Object;Ljava/lang/Object;)V")
        val panels = mutableClassDefBy("Lanma;")
        panels.methods.single { it.name == "l" && it.parameterTypes.map { p -> p.toString() } ==
            listOf("Landroid/widget/RelativeLayout;", "Landroid/widget/RelativeLayout;") }
            .addInstructions(0, "invoke-static/range {p0 .. p1}, $native->capturePanelOwner(Ljava/lang/Object;Ljava/lang/Object;)V")
        panels.methods.single { it.name == "u" && it.parameterTypes.size == 6 }
            .addInstructions(0, """
                invoke-static/range {p0 .. p1}, $native->nativePanel(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object p1
                check-cast p1, Lbqri;
            """)
        mutableClassDefBy("Lanpd;").methods.single { it.name == "c" && it.parameterTypes.size == 6 }
            .addInstructionsWithLabels(0, """
                invoke-static/range {p1 .. p1}, $native->useSavedPanel(Ljava/lang/String;)Z
                move-result v0
                if-eqz v0, :online
                return-void
                :online
                nop
            """)
        val browse = mutableClassDefBy("Ljlz;")
        browse.methods.single { it.name == "p" && it.parameterTypes.map { p -> p.toString() } == listOf("Lkte;") }
            .addInstructionsWithLabels(0, """
                invoke-static/range {p0 .. p1}, $hook->browse(Ljava/lang/Object;Ljava/lang/Object;)V
                invoke-static/range {p0 .. p1}, $native->browse(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object p1
                if-nez p1, :apply_model
                return-void
                :apply_model
                check-cast p1, Lkte;
            """)
        browse.methods.single { it.name == "fp" && it.parameterTypes.map { p -> p.toString() } == listOf("Lbbtf;", "Lbbtd;") }
            .addInstructions(0, "invoke-static/range {p0 .. p1}, $hook->continuation(Ljava/lang/Object;Ljava/lang/Object;)V")
        val entity = mutableClassDefBy("Ljko;")
        entity.methods.single { it.name == "j" && it.parameterTypes.map { p -> p.toString() } == listOf("Lktg;") }
            .addInstructions(0, "invoke-static/range {p0 .. p1}, $hook->playlistModel(Ljava/lang/Object;Ljava/lang/Object;)V")
        entity.methods.single { it.name == "p" && it.parameterTypes.map { p -> p.toString() } == listOf("Ljava/lang/Object;", "Ljava/util/Map;") }
            .addInstructions(0, "invoke-static/range {p0 .. p1}, $hook->playlistRenderer(Ljava/lang/Object;Ljava/lang/Object;)V")
        mutableClassDefBy("Liqf;").methods.single { it.name == "a" && it.parameterTypes.map { p -> p.toString() } == listOf("Lkte;") }
            .addInstructions(0, "invoke-static/range {p0 .. p0}, $hook->account(Ljava/lang/Object;)V")
        val historyClient = mutableClassDefBy("Lapua;").methods.single { it.name == "<init>" }
        historyClient.addInstructions(historyClient.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID },
            "invoke-static/range {p0 .. p0}, $hook->rememberBrowseClient(Ljava/lang/Object;)V")
        mutableClassDefBy("Lcom/google/android/apps/youtube/music/activities/MusicActivity;").methods
            .single { it.name == "onResume" && it.parameterTypes.isEmpty() }
            .addInstructions(0, "invoke-static/range {p0 .. p0}, Lapp/morphe/extension/music/patches/jam/CarAutoSaveActivity;->onMusicResume(Landroid/content/Context;)V")
        val resolver = CommandResolverFingerprint.method
        resolver.addInstructions(0, """
            invoke-static/range {p1 .. p2}, $native->command(Ljava/lang/Object;Ljava/util/Map;)Ljava/lang/Object;
            move-result-object p1
            check-cast p1, ${resolver.parameterTypes[1]}
        """)
        mutableClassDefBy("Lome;").methods.single { it.name == "a" && it.parameterTypes.map { p -> p.toString() } == listOf("Lcaxy;") }
            .addInstructionsWithLabels(0, """
                invoke-static/range {p1 .. p1}, $native->localQueue(Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v0
                if-eqz v0, :normal
                check-cast v0, Lcom/google/common/util/concurrent/ListenableFuture;
                return-object v0
                :normal
                nop
            """)
    }
}
