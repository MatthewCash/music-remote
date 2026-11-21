package app.morphe.patches.music.interaction.jam

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.util.getReference
import app.morphe.patches.shared.misc.videoinformation.PlayerControllerSetTimeReferenceFingerprint
import app.morphe.util.getMutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

private const val REMOTE = "Lapp/morphe/extension/music/patches/jam/RemoteNativeUi;"
private const val TRACKS = "Lapp/morphe/extension/music/patches/jam/RemoteNativeUi\$Tracks;"
private const val PROGRESS = "Lapp/morphe/extension/music/patches/jam/RemoteNativeUi\$Progress;"
private const val OBJECT = "Ljava/lang/Object;"

/** Resolve native UI streams structurally; do not patch, tick, or seek the audio engine. */
internal fun BytecodePatchContext.installRemoteNativeUi(queue: JamQueueAbi) {
    installRemoteCarousel()
    val controls = mutableClassDefBy("Lcom/google/android/apps/youtube/music/watchpage/MusicPlaybackControls;")
    val renderControls = controls.methods.single { it.name == "e" && it.parameterTypes.isEmpty() && it.returnType == "V" }
    require(renderControls.instructions.count { it.getReference<MethodReference>()?.name == "setAlpha" } == 4) {
        "Native skip-button presentation ABI changed"
    }
    val renderControlsName = renderControls.name
    renderControls.setName("patch_remoteLocalControls")
    // The optimized native body reuses its receiver register. Preserve the
    // receiver in a separate bridge rather than injecting at its return.
    controls.addBridge(renderControlsName, emptyList(), "V", 1, renderControls.accessFlags, """
        invoke-virtual {p0}, $renderControls
        invoke-static {p0}, Lapp/morphe/extension/music/patches/jam/RemoteControls;->render(Landroid/view/View;)V
        return-void
    """)
    val itemType = queue.item.type
    val event = Fingerprint(name = "<init>", parameters = listOf(itemType), returnType = "V").matchAll()
        .filter { match ->
            match.originalClassDef.fields.count() == 1 && match.originalClassDef.methods.any {
                it.parameterTypes.isEmpty() && it.returnType == "Lj$/util/Optional;"
            }
        }.single().originalClassDef
    val callback = Fingerprint(returnType = "V", parameters = listOf(OBJECT, "L"), filters = listOf(
        methodCall(definingClass = event.type, name = "<init>", parameters = listOf(itemType))
    )).method.getMutableMethod()
    val owner = mutableClassDefBy(callback.definingClass)
    owner.interfaces.add(TRACKS)
    val callbackName = callback.name
    callback.setName("patch_remoteLocalTrack")
    owner.addBridge(callbackName, callback.parameterTypes.map { it.toString() }, "V", 4, callback.accessFlags, """
        invoke-static {p0, p1}, $REMOTE->track(${TRACKS}${OBJECT})Z
        move-result v0
        if-nez v0, :done
        invoke-virtual {p0, p1, p2}, $callback
        :done
        return-void
    """)
    owner.addBridge("patch_remoteTrack", listOf(OBJECT), "V", 3, body = """
        const/4 v0, 0x0
        invoke-virtual {p0, p1, v0}, $callback
        return-void
    """)
    owner.methods.filter { it.name == "<init>" }.forEach { ctor ->
        val end = ctor.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID }
        ctor.addInstructions(end, "invoke-static/range {p0 .. p0}, $REMOTE->capture($TRACKS)V")
    }

    val signature = listOf("J", "J", "J", "J", "J", "J", "J", "Z", "Ljava/lang/String;")
    val timeCtor = PlayerControllerSetTimeReferenceFingerprint.method.instructions.mapNotNull {
        it.getReference<MethodReference>()
    }.single { it.name == "<init>" && it.parameterTypes.map { p -> p.toString() } == signature }
    val timeClass = classDefBy(timeCtor.definingClass)
    val timeFields = timeClass.methods.single { it.name == "<init>" && it.parameterTypes.map { p -> p.toString() } == signature }
        .implementation!!.instructions.filter { it.opcode == Opcode.IPUT_WIDE }.map { it.getReference<FieldReference>()!! }
    require(timeFields.size == 7) { "Remote native progress schema changed" }
    val director = PlayerControllerSetTimeReferenceFingerprint.method.definingClass
    val nativeClock = Fingerprint(name = "<init>", parameters = listOf(director)).matchAll().filter { match ->
        match.originalClassDef.methods.count { it.returnType == "J" && it.parameterTypes.isEmpty() } == 2 &&
            match.originalClassDef.fields.count { it.type == "Ljava/lang/ref/WeakReference;" } == 2
    }.single().originalClassDef
    val reportingFields = PlayerControllerSetTimeReferenceFingerprint.method.instructions
        .filter { it.opcode == Opcode.IGET_WIDE }.mapNotNull { it.getReference<FieldReference>() }.toList()
    require(reportingFields.size == 2) { "Native progress boundaries changed" }
    val durationField = reportingFields.last()
    nativeClock.methods.filter { it.returnType == "J" && it.parameterTypes.isEmpty() }.forEach { getter ->
        val duration = getter.implementation!!.instructions.any { it.getReference<FieldReference>() == durationField }
        val method = getter.getMutableMethod()
        require(method.implementation!!.registerCount - 1 >= 2)
        method.addInstructions(0, """
            invoke-static {}, Lapp/morphe/extension/music/patches/jam/DesktopRemote;->active()Z
            move-result v0
            if-eqz v0, :local
            invoke-static {}, $REMOTE->${if (duration) "duration" else "position"}()J
            move-result-wide v0
            return-wide v0
            :local
            nop
        """)
    }
    val cpn = timeClass.fields.single { it.type == "Ljava/lang/String;" }
    val busClass = Fingerprint(name = "<clinit>", strings = listOf("com/google/android/libraries/youtube/common/eventbus/EventBus")).originalClassDef
    val post = busClass.methods.single { method ->
        method.parameterTypes.map { it.toString() } == listOf(OBJECT) && method.returnType == "V" &&
            method.implementation?.instructions?.any { it is NarrowLiteralInstruction && it.narrowLiteral == 0 } == true &&
            method.implementation?.instructions?.mapNotNull { it.getReference<MethodReference>() }?.any {
                it.definingClass == busClass.type && it.parameterTypes.map { p -> p.toString() } == listOf(OBJECT, OBJECT, "Z")
            } == true
    }.getMutableMethod()
    val bus = mutableClassDefBy(busClass.type)
    bus.interfaces.add(PROGRESS)
    val postName = post.name
    val publisher = Fingerprint(returnType = "V", parameters = listOf(timeClass.type), filters = listOf(
        methodCall(definingClass = busClass.type, name = postName, parameters = listOf(OBJECT), returnType = "V")
    )).originalClassDef
    val publisherConstructor = mutableClassDefBy(publisher.type).methods.single {
        it.name == "<init>" && it.parameterTypes.firstOrNull()?.toString() == busClass.type
    }
    publisherConstructor.addInstructions(
        publisherConstructor.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID },
        "invoke-static/range {p1 .. p1}, $REMOTE->captureProgress($PROGRESS)V"
    )
    post.setName("patch_remoteLocalProgress")
    bus.addBridge(postName, listOf(OBJECT), "V", 3, post.accessFlags, """
        instance-of v0, p1, ${timeClass.type}
        if-eqz v0, :local
        invoke-static {p0, p1}, $REMOTE->progress(${PROGRESS}${OBJECT})Z
        move-result v0
        if-nez v0, :done
        :local
        invoke-virtual {p0, p1}, $post
        :done
        return-void
    """)
    bus.addBridge("patch_remoteProgress", listOf(OBJECT, "J", "J"), "V", 23, body = """
        move-object/from16 v0, p1
        check-cast v0, ${timeClass.type}
        if-eqz v0, :initial
        iget-wide v3, v0, ${timeFields[1]}
        iget-wide v5, v0, ${timeFields[2]}
        iget-object v15, v0, $cpn
        goto :ready
        :initial
        const-wide/16 v3, -0x1
        const-wide/16 v5, 0x0
        const-string v15, ""
        :ready
        move-object/from16 v16, v15
        move-wide/from16 v1, p2
        move-wide/from16 v7, p4
        move-wide/from16 v9, p2
        move-wide/from16 v11, p2
        invoke-static {}, Landroid/os/SystemClock;->elapsedRealtime()J
        move-result-wide v13
        const/4 v15, 0x0
        new-instance v0, ${timeClass.type}
        invoke-direct/range {v0 .. v16}, $timeCtor
        move-object/from16 v1, p0
        invoke-virtual {v1, v0}, $post
        return-void
    """)
    // Display-only remote queue changes must never serialize remote watch-page
    // snapshots into the paused local playback queue's persistence journal.
    // That journal otherwise accumulates megabyte-sized blobs until OOM.
    val persistence = mutableClassDefBy("Lods;")
    val persistenceCallbacks = persistence.methods.filter {
        it.returnType == "V" && when (it.name) {
            "a" -> it.parameterTypes.map { p -> p.toString() } == listOf("[B")
            "p", "q", "r" -> it.parameterTypes.map { p -> p.toString() } == listOf("Lblum;")
            "c", "d", "iX", "k", "fL" -> it.parameterTypes.map { p -> p.toString() } == listOf("I", "I")
            "fs" -> it.parameterTypes.map { p -> p.toString() } == listOf("I")
            else -> false
        }
    }
    require(persistenceCallbacks.size == 10) { "Local queue persistence ABI changed" }
    persistenceCallbacks.forEach { callback ->
        val name = callback.name
        val parameters = callback.parameterTypes.map { it.toString() }
        callback.setName("patch_remoteLocalPersistence_$name")
        persistence.addBridge(name, parameters, "V", parameters.size + 2, callback.accessFlags, """
            invoke-static {}, Lapp/morphe/extension/music/patches/jam/DesktopRemote;->active()Z
            move-result v0
            if-eqz v0, :remote_persistence_local
            return-void
            :remote_persistence_local
            invoke-virtual/range {p0 .. p${parameters.size}}, $callback
            return-void
        """)
    }
}
