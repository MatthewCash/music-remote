package app.morphe.patches.music.interaction.jam

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.util.getReference
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

private const val CAROUSEL = "Lapp/morphe/extension/music/patches/jam/RemoteCarousel;"
private const val CONTROLLER = "Lapp/morphe/extension/music/patches/jam/RemoteCarousel\$Controller;"
private const val ARTWORK = "Lapp/morphe/extension/music/patches/jam/RemoteCarouselArtwork;"

/** Exact, guarded presentation ABI for the pinned phone target. No gesture interception. */
internal fun BytecodePatchContext.installRemoteCarousel() {
    val aspect = mutableClassDefBy("Lcom/google/android/libraries/youtube/common/ui/FixedAspectRatioFrameLayout;")
    val ratio = aspect.fields.single { it.name == "a" && it.type == "F" }
    aspect.interfaces.add("Lapp/morphe/extension/music/patches/jam/RemoteCarouselArtwork\$Aspect;")
    aspect.addBridge("patch_remoteAspect", listOf("F"), "V", 3, body = """
        iget v0, p0, $ratio
        cmpl-float v0, v0, p1
        if-eqz v0, :done
        iput p1, p0, $ratio
        invoke-virtual {p0}, Landroid/view/View;->requestLayout()V
        :done
        return-void
    """)
    val holder = mutableClassDefBy("Lrtw;")
    val geometry = holder.methods.single { it.name == "D" && it.parameterTypes.map { p -> p.toString() } == listOf("Lrtx;") }
    val aspectWrites = geometry.instructions.toList().withIndex().filter {
        it.value.opcode == Opcode.IPUT && it.value.getReference<FieldReference>()?.let { field ->
            field.definingClass == aspect.type && field.name == ratio.name && field.type == "F"
        } == true
    }
    require(aspectWrites.size == 1) { "Carousel aspect write ABI changed" }
    aspectWrites.forEach { (index, instruction) ->
        val write = instruction as TwoRegisterInstruction
        geometry.addInstructions(index, """
            invoke-static {v${write.registerB}, v${write.registerA}}, $ARTWORK->ratio(Landroid/view/View;F)F
            move-result v${write.registerA}
        """)
    }
    geometry.setName("patch_remoteLocalGeometry")
    holder.addBridge("D", listOf("Lrtx;"), "V", 3, geometry.accessFlags, """
        invoke-virtual {p0, p1}, $geometry
        iget-object v0, p0, Lrtw;->s:Landroid/view/View;
        invoke-static {v0}, $ARTWORK->layout(Landroid/view/View;)V
        return-void
    """)
    val thumbnailLoader = mutableClassDefBy("Lbdrc;")
    val load = thumbnailLoader.methods.single { it.name == "g" && it.parameterTypes.map { p -> p.toString() } == listOf("Lcbxj;", "Lqob;") }
    load.setName("patch_remoteLocalThumbnail")
    thumbnailLoader.addBridge("g", listOf("Lcbxj;", "Lqob;"), "V", 4, load.accessFlags, """
        iget-object v0, p0, Lbdrc;->a:Landroid/widget/ImageView;
        invoke-static {v0}, $ARTWORK->owns(Landroid/widget/ImageView;)Z
        move-result v0
        if-eqz v0, :local
        # Cancel the old native callback tag and layout listener, not drawing.
        invoke-virtual {p0}, Lbdrc;->b()V
        return-void
        :local
        invoke-virtual {p0, p1, p2}, $load
        return-void
    """)
    // Native observable lists deliberately do not implement java.util.List.
    mutableClassDefBy("Laixv;").interfaces.add("Lapp/morphe/extension/music/patches/jam/RemoteCarousel\$Items;")
    listOf("Lrty;", "Lrtt;").forEach { type ->
        val adapter = mutableClassDefBy(type)
        val list = adapter.fields.single { it.name == "d" && it.type == "Laixv;" }
        val bind = adapter.methods.single { it.name == "o" && it.parameterTypes.map { p -> p.toString() } == listOf("Lus;", "I") }
        val original = bind.instructions.toList()
        val lookups = original.indices.filter { original[it].getReference<MethodReference>()?.let { ref ->
            ref.definingClass == "Lazjx;" && ref.parameterTypes.map { p -> p.toString() } == listOf("I") &&
                ref.returnType.startsWith("L")
        } == true }
        require(lookups.size == if (type == "Lrty;") 1 else 2) { "Carousel row lookup ABI changed: $type" }
        original.indices.reversed().forEach { index ->
            val instruction = original[index]
            when {
                index in lookups -> {
                    val call = instruction as FiveRegisterInstruction
                    bind.replaceInstruction(index, "invoke-static {v${call.registerC}, v${call.registerD}}, $CAROUSEL->item(Ljava/lang/Object;I)Ljava/lang/Object;")
                }
                instruction.opcode == Opcode.CHECK_CAST && instruction.getReference<TypeReference>()?.type == "Lazjx;" ->
                    bind.replaceInstruction(index, "nop")
                instruction.opcode == Opcode.IGET_OBJECT && instruction.getReference<FieldReference>()?.name == list.name &&
                    instruction.getReference<FieldReference>()?.definingClass == type -> {
                    val register = (instruction as TwoRegisterInstruction).registerA
                    bind.addInstructions(index + 1, """
                        invoke-static/range {v$register .. v$register}, $CAROUSEL->list(Ljava/lang/Object;)Ljava/lang/Object;
                        move-result-object v$register
                        check-cast v$register, Laixv;
                    """)
                }
            }
        }
        if (type == "Lrtt;") {
            val textWrites = bind.instructions.toList().withIndex().filter {
                it.value.getReference<MethodReference>()?.let { ref ->
                    ref.definingClass == "Landroid/widget/TextView;" && ref.name == "setText" &&
                        ref.parameterTypes.map { p -> p.toString() } == listOf("Ljava/lang/CharSequence;")
                } == true
            }
            require(textWrites.size == 2) { "Mini-player text ABI changed" }
            textWrites.forEach { (index, instruction) ->
                val call = instruction as FiveRegisterInstruction
                bind.replaceInstruction(index, "invoke-static {v${call.registerC}, v${call.registerD}}, Lapp/morphe/extension/music/patches/jam/RemoteLabels;->setMiniText(Landroid/widget/TextView;Ljava/lang/CharSequence;)V")
            }
        }
        val holderType = if (type == "Lrty;") "Lrtw;" else "Lrts;"
        bind.setName("patch_remoteBindRow")
        adapter.addBridge("o", listOf("Lus;", "I"), "V", 4, bind.accessFlags, """
            move-object v0, p1
            check-cast v0, $holderType
            iget-object v0, v0, $holderType->s:Landroid/view/View;
            invoke-static {v0, p2}, $ARTWORK->bind(Landroid/view/View;I)V
            invoke-virtual {p0, p1, p2}, $bind
            return-void
        """)
        val count = adapter.methods.single { it.name == "a" && it.parameterTypes.isEmpty() && it.returnType == "I" }
        val name = count.name
        count.setName("patch_remoteLocalCount")
        adapter.addBridge(name, emptyList(), "I", 2, count.accessFlags, """
            invoke-static {}, Lapp/morphe/extension/music/patches/jam/DesktopRemote;->active()Z
            move-result v0
            if-eqz v0, :local
            invoke-static {}, $CAROUSEL->count()I
            move-result v0
            return v0
            :local
            invoke-virtual {p0}, $count
            move-result v0
            return v0
        """)
    }
    val controller = mutableClassDefBy("Lrtm;")
    require(controller.fields.count { it.type == "Landroidx/viewpager2/widget/ViewPager2;" } == 2)
    controller.interfaces.add(CONTROLLER)
    controller.addBridge("patch_remoteCarousel", listOf("I"), "V", 4, body = """
        invoke-static {}, Lapp/morphe/extension/music/patches/jam/DesktopRemote;->active()Z
        move-result v0
        if-nez v0, :notify
        iget-object v0, p0, Lrtm;->g:Lrty;
        iget-object v1, v0, Lrty;->d:Laixv;
        invoke-interface {v1}, Laixv;->size()I
        move-result v1
        iput v1, v0, Lrty;->m:I
        iget-object v0, p0, Lrtm;->n:Lrtt;
        iget-object v1, v0, Lrtt;->d:Laixv;
        invoke-interface {v1}, Laixv;->size()I
        move-result v1
        iput v1, v0, Lrtt;->l:I
        :notify
        iget-object v0, p0, Lrtm;->g:Lrty;
        invoke-virtual {v0}, Lrty;->eX()V
        iget-object v0, p0, Lrtm;->n:Lrtt;
        invoke-virtual {v0}, Lrtt;->eX()V
        invoke-static {}, Lapp/morphe/extension/music/patches/jam/DesktopRemote;->active()Z
        move-result v0
        if-eqz v0, :local
        if-ltz p1, :done
        const/4 v0, 0x0
        invoke-virtual {p0, p1, v0}, Lrtm;->b(IZ)V
        goto :done
        :local
        const/4 v0, 0x0
        invoke-virtual {p0, v0, v0}, Lrtm;->i(II)V
        invoke-virtual {p0}, Lrtm;->a()V
        :done
        return-void
    """)
    controller.methods.filter { it.name == "<init>" }.forEach { ctor ->
        ctor.addInstructions(ctor.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID },
            "invoke-static/range {p0 .. p0}, $CAROUSEL->capture($CONTROLLER)V")
    }
    // Local queue notifications must not reindex or notify the remote adapters.
    listOf("c", "d", "k", "iX", "fL", "i").forEach { name ->
        val method = controller.methods.singleOrNull { it.name == name && it.returnType == "V" }
            ?: error("Carousel controller notification ABI changed: $name")
        val parameters = method.parameterTypes.map { it.toString() }
        method.setName("patch_remoteLocalCarousel_$name")
        controller.addBridge(name, parameters, "V", parameters.size + 2, method.accessFlags, """
            invoke-static {}, Lapp/morphe/extension/music/patches/jam/DesktopRemote;->active()Z
            move-result v0
            if-nez v0, :done
            invoke-virtual/range {p0 .. p${parameters.size}}, $method
            :done
            return-void
        """)
    }
    // Pager availability belongs to the remote queue, not local watch eligibility.
    val presentation = controller.methods.single { it.name == "a" && it.parameterTypes.isEmpty() && it.returnType == "V" }
    presentation.setName("patch_remoteLocalCarouselPresentation")
    controller.addBridge("a", emptyList(), "V", 3, presentation.accessFlags, """
        invoke-static {}, Lapp/morphe/extension/music/patches/jam/DesktopRemote;->active()Z
        move-result v0
        if-eqz v0, :local
        iget-object v0, p0, Lrtm;->l:Landroidx/viewpager2/widget/ViewPager2;
        const/4 v1, 0x0
        invoke-virtual {v0, v1}, Landroid/view/View;->setVisibility(I)V
        const/4 v1, 0x1
        invoke-virtual {v0, v1}, Landroidx/viewpager2/widget/ViewPager2;->i(Z)V
        iget-object v0, p0, Lrtm;->m:Landroidx/viewpager2/widget/ViewPager2;
        const/4 v1, 0x0
        invoke-virtual {v0, v1}, Landroid/view/View;->setVisibility(I)V
        const/4 v1, 0x1
        invoke-virtual {v0, v1}, Landroidx/viewpager2/widget/ViewPager2;->i(Z)V
        return-void
        :local
        invoke-virtual {p0}, $presentation
        return-void
    """)
    val miniPresentation = controller.methods.single { it.name == "o" && it.parameterTypes.isEmpty() && it.returnType == "V" }
    miniPresentation.addInstructions(0, """
        invoke-static {}, Lapp/morphe/extension/music/patches/jam/DesktopRemote;->active()Z
        move-result v0
        if-eqz v0, :local_mini_presentation
        return-void
        :local_mini_presentation
        nop
    """)
    val callback = mutableClassDefBy("Lrtl;")
    val state = callback.methods.single { it.name == "b" && it.parameterTypes.map { p -> p.toString() } == listOf("I") }
    state.addInstructions(0, "invoke-static {p0, p1}, $CAROUSEL->state(Ljava/lang/Object;I)V")
    val selected = callback.methods.single { it.name == "d" && it.parameterTypes.map { p -> p.toString() } == listOf("I") }
    selected.setName("patch_remoteLocalSelected")
    callback.addBridge("d", listOf("I"), "V", 3, selected.accessFlags, """
        invoke-static {p0, p1}, $CAROUSEL->selected(Ljava/lang/Object;I)Z
        move-result v0
        if-nez v0, :done
        invoke-virtual {p0, p1}, $selected
        :done
        return-void
    """)
}
