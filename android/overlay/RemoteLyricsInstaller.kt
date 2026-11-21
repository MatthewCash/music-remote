package app.morphe.patches.music.interaction.jam

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.BytecodePatchContext
import com.android.tools.smali.dexlib2.Opcode

private const val LYRICS = "Lapp/morphe/extension/music/patches/jam/RemoteLyrics;"
private const val REQUESTS = "Lapp/morphe/extension/music/patches/jam/RemoteLyrics\$Requests;"
private const val PANELS = "Lapp/morphe/extension/music/patches/jam/RemoteLyrics\$Panels;"
private const val ACTIONS = "Lapp/morphe/extension/music/patches/jam/RemoteLyrics\$Actions;"

/** Explicit, fail-closed presentation ABI for the validated YTM 9.20.53 layout. */
internal fun BytecodePatchContext.installRemoteLyrics() {
    // The action bar retains its own watch-next response. Updating engagement
    // panels alone leaves the Lyrics button bound to the paused local song.
    val actions = mutableClassDefBy("Lrmc;")
    actions.interfaces.add(ACTIONS)
    actions.addBridge("patch_remoteActions", listOf("Ljava/lang/Object;"), "V", 3, body = """
        check-cast p1, Lapfa;
        invoke-virtual {p0}, Lrmc;->a()V
        iget-object v0, p1, Lapfa;->b:Ljava/lang/String;
        iput-object v0, p0, Lrmc;->h:Ljava/lang/String;
        iput-object p1, p0, Lrmc;->k:Lapfa;
        invoke-virtual {p0, v0, p1}, Lrmc;->c(Ljava/lang/String;Lapfa;)V
        return-void
    """)
    actions.methods.filter { it.name == "<init>" }.forEach { ctor ->
        ctor.addInstructions(ctor.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID },
            "invoke-static/range {p0 .. p0}, $LYRICS->captureActions($ACTIONS)V")
    }
    val source = mutableClassDefBy("Lbacs;")
    require(source.methods.any { it.name == "b" && it.parameterTypes.map { p -> p.toString() } == listOf("Lazuz;") })
    source.interfaces.add(REQUESTS)
    source.addBridge("patch_remoteNext", listOf("Ljava/lang/Object;"), "Ljava/util/concurrent/Future;", 3, body = """
        check-cast p1, Lazkr;
        invoke-interface {p1}, Lazkr;->n()Lazuz;
        move-result-object v0
        invoke-virtual {p0, v0}, Lbacs;->b(Lazuz;)Lcom/google/common/util/concurrent/ListenableFuture;
        move-result-object v0
        return-object v0
    """)
    source.addBridge("patch_remoteResponseId", listOf("Ljava/lang/Object;"), "Ljava/lang/String;", 2, body = """
        check-cast p1, Lapfa;
        iget-object p1, p1, Lapfa;->b:Ljava/lang/String;
        return-object p1
    """)
    source.methods.filter { it.name == "<init>" }.forEach { ctor ->
        ctor.addInstructions(ctor.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID },
            "invoke-static/range {p0 .. p0}, $LYRICS->captureRequests($REQUESTS)V")
    }
    val owner = mutableClassDefBy("Lanma;")
    owner.interfaces.add(PANELS)
    val apply = owner.methods.single { it.name == "m" && it.parameterTypes.map { p -> p.toString() } == listOf("Lapfa;") }
    apply.setName("patch_remoteLocalPanels")
    owner.addBridge("m", listOf("Lapfa;"), "V", 3, apply.accessFlags, """
        invoke-static {p0, p1}, $LYRICS->panels(${PANELS}Ljava/lang/Object;)Z
        move-result v0
        if-nez v0, :done
        invoke-virtual {p0, p1}, $apply
        :done
        return-void
    """)
    owner.addBridge("patch_remotePanels", listOf("Ljava/lang/Object;"), "V", 3, body = """
        check-cast p1, Lapfa;
        # The custom renderer owns song content independently of the native shell.
        # On-demand Lyrics panels are NOT registered by watch-next, so destroying
        # that shell makes a later show-by-id impossible.
        invoke-static {}, $LYRICS->preservePanel()Z
        move-result v0
        if-nez v0, :apply
        invoke-virtual {p0}, Lanma;->q()V
        invoke-virtual {p0}, Lanma;->w()V
        :apply
        invoke-virtual {p0, p1}, $apply
        return-void
    """)
    owner.addBridge("patch_remotePanelId", emptyList(), "Ljava/lang/String;", 2, body = """
        invoke-virtual {p0}, Lanma;->k()Ljava/lang/String;
        move-result-object v0
        return-object v0
    """)
    owner.addBridge("patch_remoteOpenPanel", listOf("Ljava/lang/String;"), "V", 5, body = """
        invoke-virtual {p0, p1}, Lanma;->z(Ljava/lang/String;)Z
        move-result v0
        if-eqz v0, :done
        # Reopen by panel id only, never replay the old song's embedded content.
        new-instance v0, Lcauu;
        invoke-direct {v0}, Lcauu;-><init>()V
        iget-object v1, v0, Lblvq;->instance:Lblvx;
        check-cast v1, Lcauv;
        const/4 v2, 0x1
        iput v2, v1, Lcauv;->d:I
        iput-object p1, v1, Lcauv;->e:Ljava/lang/Object;
        invoke-virtual {v0}, Lblvq;->build()Lblvx;
        move-result-object v1
        new-instance v0, Lbown;
        invoke-direct {v0}, Lbown;-><init>()V
        sget-object v2, Lcauv;->b:Lblvv;
        invoke-virtual {v0, v2, v1}, Lblvs;->e(Lblve;Ljava/lang/Object;)V
        invoke-virtual {v0}, Lblvq;->build()Lblvx;
        move-result-object v0
        check-cast v0, Lbowo;
        const/4 v1, 0x0
        invoke-virtual {p0, v0, v1}, Lanma;->e(Lbowo;Lankj;)Lankm;
        :done
        return-void
    """)
    val close = mutableClassDefBy("Lanla;").methods.single { it.name == "onClick" }
    close.addInstructions(0, "invoke-static {}, $LYRICS->closeRequested()V")
    owner.addBridge("patch_remotePanelView", emptyList(), "Landroid/view/View;", 2, body = """
        invoke-virtual {p0}, Lanma;->a()Landroid/view/View;
        move-result-object v0
        return-object v0
    """)
    owner.methods.filter { it.name == "<init>" }.forEach { ctor ->
        ctor.addInstructions(ctor.instructions.indexOfLast { it.opcode == Opcode.RETURN_VOID },
            "invoke-static/range {p0 .. p0}, $LYRICS->capturePanels($PANELS)V")
    }
    val register = owner.methods.single { it.name == "s" && it.parameterTypes.map { p -> p.toString() } == listOf("Lbqri;") }
    require(owner.methods.any { it.name == "u" && it.parameterTypes.size == 6 })
    register.setName("patch_remoteLocalRegister")
    owner.addBridge("s", listOf("Lbqri;"), "V", 9, register.accessFlags, """
        invoke-static {}, $LYRICS->forceRefresh()Z
        move-result v0
        if-eqz v0, :local
        move-object v0, p0
        move-object v1, p1
        # A force-update flag still permits ankm.H() to retain the previous
        # renderer. Remove and dispose that entry so a new song gets a new panel.
        invoke-static {p1}, Laodi;->c(Lbqri;)Ljava/lang/String;
        move-result-object v2
        iget-object v3, p0, Lanma;->a:Lanmj;
        iget-object v3, v3, Lanmj;->b:Ljava/util/Map;
        invoke-interface {v3, v2}, Ljava/util/Map;->remove(Ljava/lang/Object;)Ljava/lang/Object;
        move-result-object v2
        check-cast v2, Lanme;
        if-eqz v2, :register
        const/4 v3, 0x5
        invoke-virtual {v2, v3}, Lanme;->b(I)V
        :register
        const/4 v2, 0x0
        const/4 v3, 0x1
        const/4 v4, 0x0
        const/4 v5, 0x0
        const/4 v6, 0x0
        invoke-virtual/range {v0 .. v6}, Lanma;->u(Lbqri;Lbtky;ZLbowo;ZLbeko;)V
        return-void
        :local
        invoke-virtual {p0, p1}, $register
        return-void
    """)
}
