//~ gui_extraction
package quoi.module.impl.dungeon.legitroutes

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.Vec3
import quoi.api.input.Keybinds
import quoi.module.impl.dungeon.LegitRoutes
import quoi.utils.ChatUtils.modMessage
import java.util.Locale

internal class RouteEditorScreen : Screen(Component.literal("Route editor")) {
    private val routes get() = LegitRoutes
    private var tab = 0
    private var page = 0
    private var binding: Int? = null
    private var linkingFrom: String? = null
    private var lastScope = ""
    private val labels = mutableListOf<Triple<String,Int,Int>>()
    private fun button(text: String, x: Int, y: Int, w: Int, active: Boolean = true, action: () -> Unit) {
        addRenderableWidget(Button.builder(Component.literal(text)) { action() }.bounds(x,y,w,18).build().apply { this.active = active })
    }
    private fun field(value: String, x: Int, y: Int, w: Int): EditBox =
        addRenderableWidget(EditBox(font,x,y,w,18,Component.literal("Value")).apply { this.value = value; setMaxLength(64) })
    private fun number(value: Double) = String.format(Locale.ROOT,"%.4f",value).trimEnd('0').trimEnd('.')
    private fun refresh(action: () -> Unit) {
        action()
        val index = routes.editorNodes().indexOfFirst { it.name == routes.editorSelected()?.name }
        if (index >= 0) page = index / ((height-122)/20).coerceAtLeast(1)
        rebuildWidgets()
    }
    private fun chooseAction() {
        minecraft.gui.setScreen(object : Screen(Component.literal("Choose route action")) {
            override fun init() {
                val cell = ((width-32)/2).coerceAtMost(180)
                val left = (width-cell*2-8)/2
                routes.editorActions.forEachIndexed { index, action ->
                    addRenderableWidget(Button.builder(Component.literal(action)) {
                        routes.editorAction = action
                        onClose()
                    }.bounds(left+(index%2)*(cell+8),24+(index/2)*21,cell,18).build())
                }
                addRenderableWidget(Button.builder(Component.literal("Back")) { onClose() }.bounds(width/2-45,height-24,90,18).build())
            }
            override fun extractRenderState(ctx: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, deltaTicks: Float) {
                ctx.fill(0,0,width,height,0xE0101820.toInt())
                ctx.text(font,"Choose route action",12,8,0xFFFFFFFF.toInt())
                super.extractRenderState(ctx, mouseX, mouseY, deltaTicks)
            }
            override fun onClose() { minecraft.gui.setScreen(this@RouteEditorScreen) }
            override fun isPauseScreen() = false
        })
    }
    private fun xyz(pos: Vec3, x: Int, y: Int, w: Int): List<EditBox> {
        val third = (w-8)/3
        return listOf(field(number(pos.x),x,y,third),field(number(pos.y),x+third+4,y,third),field(number(pos.z),x+2*(third+4),y,third))
    }
    private fun readXYZ(fields: List<EditBox>): Vec3? {
        val values = fields.map { it.value.trim().toDoubleOrNull() }
        if (values.any { it == null || !it.isFinite() }) { modMessage("Enter three valid coordinates: X Y Z."); return null }
        return Vec3(values[0]!!,values[1]!!,values[2]!!)
    }
    override fun init() {
        labels.clear()
        lastScope = routes.editorTitle()
        val left = (width/3).coerceIn(108,190)
        val x = left+12; val w = width-x-10
        val half = (w-4)/2
        val nodes = routes.editorNodes()
        val selected = routes.editorSelected()
        val rows = ((height-122)/20).coerceAtLeast(1)
        val pages = ((nodes.size+rows-1)/rows).coerceAtLeast(1)
        page = page.coerceIn(0,pages-1)
        button("Undo",8,28,52) { refresh { routes.editorHistory(false) } }
        button("Redo",64,28,52) { refresh { routes.editorHistory(true) } }
        button("Start node",120,28,70) { refresh { routes.editorSelectStart() } }
        button("Route 1",width-122,28,54) { refresh { routes.editorRoute(1) } }
        button("Route 2",width-64,28,54) { refresh { routes.editorRoute(2) } }
        nodes.drop(page*rows).take(rows).forEachIndexed { row, node ->
            val index = page*rows+row+1
            val text = "${if (selected?.name==node.name) ">" else ""}$index ${if (node.isStart==true) "*" else ""}${node.action}${if (node.next!=null) " >" else ""}"
            button(font.plainSubstrByWidth(text,left-20),8,70+row*20,left-8,linkingFrom!=node.name) {
                refresh {
                    val from = linkingFrom
                    if (from == null) routes.editorSelect(node.name)
                    else { routes.editorSelect(from); routes.editorLink(node.name); linkingFrom=null }
                }
            }
        }
        button("<",8,height-48,24,page>0) { page--; rebuildWidgets() }
        button(">",left-24,height-48,24,page+1<pages) { page++; rebuildWidgets() }
        labels.add(Triple("${page+1}/$pages",40,height-43))
        listOf("Actions","Position","Targets","Movement","Keys").forEachIndexed { index, name ->
            val cell = (w-8)/5
            button(if (tab==index) "[$name]" else name,x+index*(cell+2),50,cell) { tab=index; binding=null; rebuildWidgets() }
        }
        when (tab) {
            0 -> {
                button("Choose action: ${routes.editorAction}",x,70,w) { chooseAction() }
                button(if (selected!=null) "Add after selected" else "Add ring here",x,90,half) { refresh { routes.editorAdd(routes.editorAction,selected!=null) } }
                button("New start ring",x+half+4,90,half) { refresh { routes.editorAdd(routes.editorAction,false) } }
                button("Apply action type",x,110,half,selected!=null) { refresh { routes.editorApplyKind(routes.editorAction) } }
                button("Crouch: ${if (selected?.wantsSneak ?: routes.editorCrouched) "on" else "off"}",x+half+4,110,half,selected==null || selected.action in setOf("mine","walk")) {
                    refresh {
                        routes.editorCrouched = !(selected?.wantsSneak ?: routes.editorCrouched)
                        if (selected!=null) routes.editorSetCrouch(routes.editorCrouched)
                    }
                }
                button("Wait click: ${selected?.awaitClick==true}",x,130,half,selected!=null) { refresh { routes.editorChange { it.copy(awaitClick=it.awaitClick!=true) } } }
                button("Start marker: ${selected?.isStart==true}",x+half+4,130,half,selected!=null) { refresh { routes.editorChange { it.copy(isStart=it.isStart!=true) } } }
                val count = field((selected?.awaitSecrets ?: 0).toString(),x,150,half)
                button("Set secret count",x+half+4,150,half,selected!=null) {
                    val n = count.value.toIntOrNull()
                    if (n==null || n !in 0..100) modMessage("Secret count must be 0-100.") else refresh { routes.editorChange { it.copy(awaitSecrets=n) } }
                }
                button("Move earlier",x,170,half,selected!=null) { refresh { routes.editorMove(-1) } }
                button("Move later",x+half+4,170,half,selected!=null) { refresh { routes.editorMove(1) } }
                val third = (w-8)/3
                button("Delete",x,190,third,selected!=null) { refresh { routes.editorDelete() } }
                button("Link next",x+third+4,190,third,selected!=null) { linkingFrom=selected?.name; rebuildWidgets() }
                button("Unlink",x+2*(third+4),190,third,selected?.next!=null) { refresh { routes.editorLink("off") } }
            }
            1 -> {
                labels.add(Triple("Floor ring position (X Y Z)",x,71))
                val fields = xyz(selected?.let { routes.editorPosition(it) } ?: Vec3.ZERO,x,82,w)
                button("Apply position",x,103,half,selected!=null) { readXYZ(fields)?.let { pos -> refresh { routes.editorSetPosition(pos) } } }
                button("Use my feet",x+half+4,103,half,selected!=null) { refresh { routes.editorHere() } }
                labels.add(Triple("Saved aim (yaw / pitch)",x,128))
                val aim = selected?.let { routes.editorAim(it) } ?: (0f to 0f)
                val yaw = field(number(aim.first.toDouble()),x,139,half)
                val pitch = field(number(aim.second.toDouble()),x+half+4,139,half)
                button("Apply aim",x,160,half,selected!=null) {
                    val y = yaw.value.toFloatOrNull(); val p = pitch.value.toFloatOrNull()
                    if (y==null || p==null) modMessage("Enter a valid yaw and pitch.") else refresh { routes.editorSetAim(y,p) }
                }
                button("Capture my aim",x+half+4,160,half,selected!=null) { refresh { routes.editorCaptureAim() } }
                val radius = field(number(selected?.radius ?: 1.0),x,190,half)
                button("Set ring radius",x+half+4,190,half,selected!=null) {
                    val r = radius.value.toDoubleOrNull()
                    if (r==null) modMessage("Enter a radius from 0.35 to 10.") else refresh { routes.editorChange { it.copy(radius=r) } }
                }
            }
            2 -> {
                labels.add(Triple(if (selected?.action=="walk") "Walk destination: feet X Y Z" else "Target block (X Y Z)",x,71))
                val fields = xyz(selected?.let { routes.editorTarget(it) } ?: Vec3.ZERO,x,82,w)
                button("Set exact target",x,103,half,selected!=null) { readXYZ(fields)?.let { pos -> refresh { routes.editorSetTarget(pos) } } }
                button("Use my feet",x+half+4,103,half,selected?.action=="walk") { refresh { routes.editorTargetFeet() } }
                button("Toggle looked-at mining block",x,126,w,selected?.action=="mine") { refresh { routes.editorBlock("look") } }
                button("Add block below selected target",x,147,w,selected?.action=="mine") { refresh { routes.editorBlock("below") } }
                button("Capture target + aim",x,168,half,selected!=null && selected.action!="walk") { refresh { routes.editorCaptureTarget() } }
                button("Etherwarp down",x+half+4,168,half,selected!=null) { refresh { routes.editorAdd("etherwarp-down",true) } }
                button("World add key: ${if (routes.editorAppend) "after selected" else "new ring"}",x,190,w) { routes.editorAppend=!routes.editorAppend; rebuildWidgets() }
            }
            3 -> {
                labels.add(Triple("Walk while mining: stop point (X Y Z)",x,71))
                val fields = xyz(selected?.let { routes.editorMineWalkTarget(it) ?: routes.editorPosition(it) } ?: Vec3.ZERO,x,82,w)
                button("Save stop point",x,103,w,selected?.action=="mine") { readXYZ(fields)?.let { pos -> refresh { routes.editorSetMineWalk(pos) } } }
                button("Stop at my feet",x,126,w,selected?.action=="mine") { refresh { routes.editorMineWalkHere() } }
                button("Disable walk while mining",x,149,w,selected?.walksWhileMining==true) { refresh { routes.editorSetMineWalk(null) } }
                labels.add(Triple("Keeps saved aim and crouch.",x,175))
                labels.add(Triple("Applies to this mining group.",x,188))
            }
            4 -> {
                listOf("Open editor","Add action","Toggle block","Select nearest","Continue wait","Pause route","Resume route").forEachIndexed { index, name ->
                    button(if (binding==index) "$name: press key (Esc clears)" else "$name: ${routes.editorBindLabel(index)}",x,70+index*20,w) { binding=index; rebuildWidgets() }
                }
            }
        }
        button("Play room",8,height-24,90) { routes.editorPlay(); onClose() }
        button("Test sequence",102,height-24,100,selected!=null) { routes.editorTest(); onClose() }
        button("Back to world",width-112,height-24,104) { onClose() }
    }
    override fun keyPressed(event: KeyEvent): Boolean {
        binding?.let { index -> routes.editorSetBind(index,if (event.key==Keybinds.KEY_ESCAPE) Keybinds.KEY_NONE else event.key); binding=null; rebuildWidgets(); return true }
        if (event.key==Keybinds.KEY_ESCAPE && linkingFrom!=null) { linkingFrom=null; rebuildWidgets(); return true }
        return super.keyPressed(event)
    }
    override fun tick() {
        if (lastScope != routes.editorTitle()) { page=0; rebuildWidgets() }
    }
    override fun extractRenderState(ctx: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, deltaTicks: Float) {
        ctx.fill(0,0,width,height,0xE0101820.toInt())
        ctx.text(font,font.plainSubstrByWidth("Route editor - ${routes.editorTitle()}",width-16),8,10,0xFFFFFFFF.toInt())
        val node = routes.editorSelected()
        ctx.text(font,font.plainSubstrByWidth(if (linkingFrom!=null) "Choose next node:" else node?.let { "${it.name}: ${it.action} -> ${it.next ?: "ring entry"}" } ?: "Add a ring to begin.",(width/3).coerceIn(108,190)-8),8,53,0xFFFFFF55.toInt())
        labels.forEach { (label,x,y) -> ctx.text(font,label,x,y,0xFFCCCCCC.toInt()) }
        super.extractRenderState(ctx, mouseX, mouseY, deltaTicks)
    }
    override fun isPauseScreen() = false
    override fun onClose() { quoi.config.Config.save(); super.onClose() }
}
