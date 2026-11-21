package app.morphe.patches.music.interaction.jam

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.util.getReference
import app.morphe.util.getMutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

private const val REMOTE_LAYOUT = "Lapp/morphe/extension/music/patches/jam/RemoteLayout;"
private const val WATCH_WHILE_LAYOUT = "Lcom/google/android/apps/youtube/music/watchpage/ui/WatchWhileLayout;"

/**
 * Gives WatchWhileLayout a chance to constrain its browse fragment and player sheet to two
 * columns. The hook runs just before the final measure, after native strategy geometry.
 */
internal fun BytecodePatchContext.installRemoteLayout() {
    val swipe = mutableClassDefBy("Lcom/google/android/apps/youtube/music/ui/refresh/MusicSwipeRefreshLayout;")
    swipe.interfaces.add("Lapp/morphe/extension/music/patches/jam/RemoteLayout\$BrowseRefresh;")
    swipe.addBridge("patch_remoteRefresh", emptyList(), "Z", 4, body = """
        iget-object v0, p0, Landroidx/swiperefreshlayout/widget/SwipeRefreshLayout;->a:Lezg;
        if-eqz v0, :not_ready
        const/4 v1, 0x0
        :child
        invoke-virtual {p0}, Landroid/view/ViewGroup;->getChildCount()I
        move-result v2
        if-ge v1, v2, :not_ready
        invoke-virtual {p0, v1}, Landroid/view/ViewGroup;->getChildAt(I)Landroid/view/View;
        move-result-object v2
        instance-of v2, v2, Landroid/view/ViewGroup;
        if-eqz v2, :next
        invoke-virtual {p0, v1}, Landroid/view/ViewGroup;->getChildAt(I)Landroid/view/View;
        move-result-object v2
        check-cast v2, Landroid/view/ViewGroup;
        invoke-virtual {v2}, Landroid/view/ViewGroup;->getChildCount()I
        move-result v2
        if-nez v2, :ready
        :next
        add-int/lit8 v1, v1, 0x1
        goto :child
        :ready
        iget-boolean v1, p0, Landroidx/swiperefreshlayout/widget/SwipeRefreshLayout;->b:Z
        if-nez v1, :done
        invoke-interface {v0}, Lezg;->a()V
        :done
        const/4 v0, 0x1
        return v0
        :not_ready
        const/4 v0, 0x0
        return v0
    """)
    // Elements can rematerialize a collection with a new span count while Litho
    // retains the old RecyclerBinder under its unchanged component key. Re-key
    // only on a grid configuration change, so cached card trees and grid slots
    // cannot describe different layouts after a pane resize/recycling pass.
    mutableClassDefBy("Lhrz;").addBridge("patch_remoteGridSpan", emptyList(), "I", 2, body = """
        iget v0, p0, Lhrz;->e:I
        return v0
    """)
    val collectionBuilder = mutableClassDefBy("Lhsi;")
    collectionBuilder.addBridge("patch_remoteGridKey", emptyList(), "V", 4, body = """
        iget-object v0, p0, Lhsi;->a:Lhsk;
        iget-object v1, v0, Lhsk;->B:Lhss;
        instance-of v2, v1, Lhrz;
        if-eqz v2, :done
        check-cast v1, Lhrz;
        invoke-virtual {v1}, Lhrz;->patch_remoteGridSpan()I
        move-result v2
        invoke-virtual {v0}, Lhfc;->E()Ljava/lang/String;
        move-result-object v0
        invoke-static {v0, v2}, $REMOTE_LAYOUT->gridKey(Ljava/lang/String;I)Ljava/lang/String;
        move-result-object v0
        invoke-virtual {p0, v0}, Lhez;->A(Ljava/lang/String;)V
        :done
        return-void
    """)
    collectionBuilder.methods.single { it.name == "b" && it.returnType == "Lhsk;" }.addInstructions(0,
        "invoke-virtual {p0}, Lhsi;->patch_remoteGridKey()V")
    // Elements publishes its own viewport to declarative templates. It reads
    // the activity root and physical display, not the browse RecyclerView.
    val environment = mutableClassDefBy("Lxcf;").methods.single {
        it.name == "b" && it.parameterTypes.map { p -> p.toString() } == listOf("Landroid/view/View;", "I", "I", "Z")
    }
    val environmentInstructions = environment.implementation!!.instructions.toList()
    val environmentWidths = environmentInstructions.mapIndexedNotNull { index, instruction ->
        val field = instruction.getReference<FieldReference>()
        when {
            instruction.opcode == Opcode.IPUT && field?.definingClass == "Lcfof;" && field.name == "c" && field.type == "F" -> index to "elementWidthDp(F)F"
            instruction.opcode == Opcode.IPUT && field?.definingClass == "Lcfrx;" && field.name == "c" && field.type == "F" -> index to "elementWidthDp(F)F"
            else -> null
        }
    }
    require(environmentWidths.size == 2) { "Elements viewport ABI changed" }
    environmentWidths.sortedByDescending { it.first }.forEach { (index, hook) ->
        val register = (environmentInstructions[index] as OneRegisterInstruction).registerA
        environment.addInstructions(index, """
            invoke-static {v$register}, $REMOTE_LAYOUT->$hook
            move-result v$register
        """)
    }
    val watch = classDefBy(WATCH_WHILE_LAYOUT)
    val requestPlayerState = watch.methods.single {
        it.name == "J" && it.parameterTypes.map { type -> type.toString() } == listOf("Lnjd;") && it.returnType == "V"
    }.getMutableMethod()
    requestPlayerState.addInstructions(0, """
        invoke-static {p0, p1}, $REMOTE_LAYOUT->blockPlayerMinimize(Ljava/lang/Object;Ljava/lang/Object;)Z
        move-result v0
        if-eqz v0, :remote_native_state
        return-void
        :remote_native_state
        nop
    """)
    val onMeasure = watch.methods.singleOrNull {
        it.name == "onMeasure" && it.parameterTypes.map { type -> type.toString() } == listOf("I", "I")
    } ?: throw IllegalStateException("WatchWhileLayout.onMeasure changed")
    val method = onMeasure.getMutableMethod()
    val instructions = method.implementation!!.instructions.toList()
    val targets = instructions.mapIndexedNotNull { index, instruction ->
        if (instruction.opcode == Opcode.INVOKE_SUPER &&
            instruction.getReference<MethodReference>()?.let { reference ->
                reference.name == "onMeasure" && reference.parameterTypes.map { type -> type.toString() } == listOf("I", "I")
            } == true) index else null
    }
    require(targets.isNotEmpty()) { "WatchWhileLayout.onMeasure no longer calls the native measure" }
    targets.reversed().forEach { target ->
        method.addInstructions(target, "invoke-static {p0, p1, p2}, $REMOTE_LAYOUT->prepare(Ljava/lang/Object;II)V")
    }
    // Constrain the input to native geometry, not only its final container params.
    // The original MeasureSpecs passed to super.onMeasure remain full-window.
    val widthRead = instructions.indexOfFirst {
        it.getReference<MethodReference>()?.let { ref ->
            ref.definingClass == "Landroid/view/View\$MeasureSpec;" && ref.name == "getSize"
        } == true
    }
    require(widthRead >= 0 && instructions[widthRead + 1].opcode == Opcode.MOVE_RESULT)
    val widthRegister = (instructions[widthRead + 1] as OneRegisterInstruction).registerA
    method.addInstructions(widthRead + 2, """
        invoke-static {p0, v$widthRegister, p2}, $REMOTE_LAYOUT->measureWidth(Ljava/lang/Object;II)I
        move-result v$widthRegister
    """)
    // The phone strategy's pager inset must also use the column, not the window.
    val phone = mutableClassDefBy("Lrqu;")
    val measure = phone.methods.single { it.name == "l" && it.parameterTypes.map { p -> p.toString() } == listOf("I", "I") }
    val measureInstructions = measure.implementation!!.instructions.toList()
    val queueRead = measureInstructions.first { instruction ->
        instruction.getReference<FieldReference>()?.let { it.definingClass == WATCH_WHILE_LAYOUT && it.name == "ad" } == true
    }
    val queueRegister = (queueRead as OneRegisterInstruction).registerA
    val queueSizes = measureInstructions.mapIndexedNotNull { index, instruction ->
        if (index > measureInstructions.indexOf(queueRead)
            && instruction.getReference<MethodReference>()?.let { it.definingClass == "Lrqz;" && it.name == "a" } == true
            && (instruction as FiveRegisterInstruction).registerC == queueRegister) index else null
    }.take(1)
    require(queueSizes.size == 1) { "Phone queue size ABI changed" }
    queueSizes.forEach { index ->
        val call = measureInstructions[index] as FiveRegisterInstruction
        measure.replaceInstruction(index,
            "invoke-static {v${call.registerC}, v${call.registerD}, v${call.registerE}}, $REMOTE_LAYOUT->sizeQueue(Ljava/lang/Object;II)V")
    }
    // Restore only the engagement overlay's bottom inset in the native child
    // measure input. Playback controls and other Coordinator children keep theirs.
    val coordinator = mutableClassDefBy("Landroidx/coordinatorlayout/widget/CoordinatorLayout;")
    require(coordinator.methods.none { it.name == "measureChildWithMargins" }) { "Coordinator child measure ABI changed" }
    coordinator.addBridge("measureChildWithMargins", listOf("Landroid/view/View;", "I", "I", "I", "I"), "V", 8, body = """
        move v0, p4
        invoke-static {p1, p4}, $REMOTE_LAYOUT->panelHeightSpec(Ljava/lang/Object;I)I
        move-result p4
        if-eq v0, p4, :native
        # Native center gravity would move the taller overlay upward by half
        # the restored inset. Keep the compact-player boundary fixed instead.
        invoke-virtual {p1}, Landroid/view/View;->getLayoutParams()Landroid/view/ViewGroup${'$'}LayoutParams;
        move-result-object v1
        check-cast v1, Laxs;
        const v0, 0x800035
        iput v0, v1, Laxs;->c:I
        :native
        invoke-super/range {p0 .. p5}, Landroid/view/ViewGroup;->measureChildWithMargins(Landroid/view/View;IIII)V
        return-void
    """)
    val pager = phone.methods.single { it.name == "o" && it.parameterTypes.isEmpty() }
    val widthCalls = pager.implementation!!.instructions.toList().mapIndexedNotNull { index, instruction ->
        if (instruction.getReference<MethodReference>()?.let { ref ->
            ref.definingClass == WATCH_WHILE_LAYOUT && ref.name == "getMeasuredWidth"
        } == true) index else null
    }
    require(widthCalls.size == 1) { "Phone strategy pager width ABI changed" }
    widthCalls.forEach { index ->
        val register = (pager.implementation!!.instructions.elementAt(index) as FiveRegisterInstruction).registerC
        pager.replaceInstruction(index, "invoke-static {v$register}, $REMOTE_LAYOUT->strategyWidth(Ljava/lang/Object;)I")
    }
    val layout = watch.methods.single { it.name == "onLayout" }.getMutableMethod()
    val name = layout.name
    layout.setName("patch_remoteOriginalLayout")
    mutableClassDefBy(WATCH_WHILE_LAYOUT).addBridge(name, listOf("Z", "I", "I", "I", "I"), "V", 6, layout.accessFlags, """
        invoke-virtual/range {p0 .. p5}, $layout
        invoke-static/range {p0 .. p0}, $REMOTE_LAYOUT->place(Ljava/lang/Object;)V
        return-void
    """)
}
