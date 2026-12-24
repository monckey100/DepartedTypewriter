package gg.departed.basic.entries.dialogue.messengers.option

import gg.departed.basic.entries.dialogue.DepartedLang
import gg.departed.basic.entries.dialogue.DialogueMountControl
import gg.departed.basic.entries.dialogue.StoryLog
import gg.departed.basic.entries.dialogue.NpcNodController
import gg.departed.basic.entries.dialogue.Option
import gg.departed.basic.entries.dialogue.OptionContextKeys
import gg.departed.basic.entries.dialogue.OptionDialogueEntry
import gg.departed.basic.entries.dialogue.OptionMarks
import gg.departed.basic.entries.dialogue.TalkIndicator
import gg.departed.basic.entries.dialogue.useDialogueHud
import gg.departed.basic.entries.dialogue.hud.DialoguePages
import gg.departed.basic.entries.dialogue.messengers.spoken.sendSpokenDialogue
import gg.departed.basic.entries.dialogue.hud.DialogueFacing
import gg.departed.basic.entries.dialogue.hud.DialogueHudRenderer
import gg.departed.basic.entries.dialogue.hud.DialogueNpcPortrait
import gg.departed.basic.entries.dialogue.hud.HudChoice
import gg.departed.basic.entries.dialogue.hud.clearDialogueHud
import gg.departed.basic.entries.dialogue.hud.showDialogueHud
import com.typewritermc.engine.paper.entry.matches
import com.typewritermc.core.interaction.InteractionContext
import com.typewritermc.core.utils.around
import com.typewritermc.engine.paper.entry.Modifier
import com.typewritermc.engine.paper.entry.dialogue.*
import com.typewritermc.engine.paper.entry.entries.EventTrigger
import com.typewritermc.engine.paper.extensions.placeholderapi.parsePlaceholders
import com.typewritermc.engine.paper.interaction.chatHistory
import com.typewritermc.engine.paper.snippets.snippet
import com.typewritermc.engine.paper.utils.*
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.ArmorStand
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerToggleSneakEvent
import com.destroystokyo.paper.event.player.PlayerJumpEvent
import org.bukkit.plugin.java.JavaPlugin

// PacketEvents 2.x
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListenerAbstract
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.github.retrooper.packetevents.event.PacketReceiveEvent
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerInput
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientSteerVehicle

import java.time.Duration
import kotlin.math.abs
import kotlin.math.min

// -----------------------------------------------------------------------------
// Option dialogue formatting (unchanged UI, updated hint to WASD/Jump/Shift)
// -----------------------------------------------------------------------------
val optionFormat: String by snippet(
    "dialogue.option.format", """
        |<gray><st>${" ".repeat(60)}</st>
        |<white> <speaker><reset>: <text>
        |
        |<options>
        |<#5d6c78>[ <grey><white>Use</white> WASD/Scroll <grey>to choose,</grey> <white>Jump/Shift</white> to select <#5d6c78>]</#5d6c78>
        |<gray><st>${" ".repeat(60)}</st>
    """.trimMargin()
)

private val selectedPrefix: String by snippet("dialogue.option.prefix.selected", "<#78ff85>>>")
private val upPrefix: String by snippet("dialogue.option.prefix.up", "<white> ↑")
private val downPrefix: String by snippet("dialogue.option.prefix.down", "<white> ↓")
private val unselectedPrefix: String by snippet("dialogue.option.prefix.unselected", "  ")

private val selectedOption: String by snippet(
    "dialogue.option.selected",
    " <prefix> <#5d6c78>[ <white><option_text> <#5d6c78>]\n"
)
private val unselectedOption: String by snippet(
    "dialogue.option.unselected",
    " <prefix> <#5d6c78>[ <grey><option_text> <#5d6c78>]\n"
)

val optionMaxLineLength: Int by snippet("dialogue.option.maxLineLength", 40)

private val inputCooldownMs: Long by snippet(
    "dialogue.option.inputCooldownMs",
    160,
    "Minimum ms between repeated menu inputs."
)

private val delayOptionShow: Int by snippet(
    "dialogue.option.delay",
    100,
    "The delay in milliseconds between each option being shown."
)

class JavaOptionDialogueDialogueMessenger(
    player: Player,
    context: InteractionContext,
    entry: OptionDialogueEntry
) : DialogueMessenger<OptionDialogueEntry>(player, context, entry) {
    private val hudEnabled = useDialogueHud(entry)
    private val hudPortrait = if (hudEnabled) DialogueNpcPortrait(player) else null
    override val capturesChat: Boolean get() = !hudEnabled

    // --- Core state ---
    private var confirmationKeyHandler: ConfirmationKeyHandler? = null
    private val talkIndicator = TalkIndicator(player, context, entry.talkIndicator)
    private val typeDuration = entry.duration.get(player)
    private lateinit var pages: DialoguePages
    private val pageDuration get() = pages.duration(typeDuration)
    private var preMountLoc: Location? = null
    private val voiceActor = entry.voice.get(player) // Voice actor
    private val voiceText = entry.voicetext.get(player) // override voice text
    private val stopVoice = entry.stopvoice.get(player) // stop previous talking
    private val cutVoice = entry.cutvoice.get(player)

    private var selectionChangedAt = Duration.ZERO
    private var selectedIndex = 0
        set(value) {
            if (field != value) selectionChangedAt = playTime
            field = value
            this.context[entry, OptionContextKeys.SELECTED_OPTION] = value + 1 // 1-based in context
        }
    private val selected get() = usableOptions.getOrNull(selectedIndex)

    private var usableOptions: List<Option> = emptyList()
        set(value) {
            field = value
            pickedOptions = OptionMarks.picked(player, entry, value)
        }
    private var pickedOptions: Set<Option> = emptySet()
    private var speakerDisplayName = ""
    private var parsedText = ""
    private var playTime = Duration.ZERO
    private var totalDuration = Duration.ZERO
    private var completedAnimation = false
    private var lastHudSentAt = Duration.ZERO

    override val eventTriggers: List<EventTrigger>
        get() = entry.eventTriggers + (selected?.eventTriggers ?: emptyList())

    override val modifiers: List<Modifier>
        get() = entry.modifiers + (selected?.modifiers ?: emptyList())

    override var animationComplete: Boolean
        get() = playTime >= totalDuration
        set(value) {
            playTime = if (!value) Duration.ZERO else totalDuration
        }

    // --- Server-side mount + PacketEvents input ---
    private var mount: ArmorStand? = null
    private var nodNpcId: String? = null
    private var packetListener: PacketListenerAbstract? = null
    private val hasPacketEvents by lazy {
        Bukkit.getPluginManager().getPlugin("packetevents") != null ||
                Bukkit.getPluginManager().getPlugin("PacketEvents") != null
    }

    private val steerDeadzone = 0.35f //0.35f
    private var nextInputAtMs: Long = 0

    override fun init() {
        usableOptions = entry.options.filter { it.criteria.matches(player, context) }
        talkIndicator.init()

        speakerDisplayName = DepartedLang.tr(player, entry.speakerDisplayName.get(player)).parsePlaceholders(player)
        val sourceText = entry.text.get(player)
        val localText = DepartedLang.tr(player, sourceText)
        val fullText = localText.parsePlaceholders(player)
        StoryLog.record(player, speakerDisplayName, fullText)
        val chosenVoiceLine = DepartedLang.voice(player, voiceText, sourceText, localText)
            .parsePlaceholders(player)
            .stripped()
        val portrait = entry.npcSpeaker.isNotBlank() ||
            NpcNodController.resolveSpeakerId(entry.npcSpeaker, entry.speaker.get(), player) != null
        pages = DialoguePages.create(fullText.asMini(), chosenVoiceLine, portrait)
        startPage(stopVoice == true)

        super.init()
        confirmationKeyHandler = confirmationKey.handler(player) {
            confirmAndClose()
        }

        // Start mount-based control
        startMountControl()

        // Nod the speaking NPC's head while the line types out.
        runSync {
            nodNpcId = NpcNodController.resolveSpeakerId(entry.npcSpeaker, entry.speaker.get(), player)
            hudPortrait?.show(nodNpcId, DialogueFacing.resolve(entry.portraitFacing, nodNpcId))
            NpcNodController.start(nodNpcId, player, (totalDuration.toMillis() / 50L).toInt().coerceAtLeast(1))
        }
    }

    private fun startPage(stopPrevious: Boolean) {
        parsedText = pages.current.text
        playTime = Duration.ZERO
        selectionChangedAt = Duration.ZERO
        lastHudSentAt = Duration.ZERO
        completedAnimation = false
        val typing = typingDurationType.totalDuration(parsedText.stripped(), pageDuration)
        val options = if (pages.hasNext) Duration.ZERO else {
            Duration.ofMillis(usableOptions.size * delayOptionShow.toLong())
        }
        totalDuration = typing + options
        val voice = pages.current.voice
        val ticks = (typing.toMillis() / 50L).toInt().coerceAtLeast(1)
        runSync {
            if (stopPrevious) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "stoptalk ${player.name}")
            if (!voiceActor.isNullOrBlank() && voice.isNotBlank()) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "talkchar $voiceActor ${player.name} $voice")
            }
            if (nodNpcId != null) NpcNodController.start(nodNpcId, player, ticks)
        }
    }

    override fun tick(context: TickContext) {
        super.tick(context)
        talkIndicator.tick()
        val isFirst = playTime == Duration.ZERO
        playTime += context.deltaTime
        if (state != MessengerState.RUNNING) return

        hudPortrait?.tick(playTime < typingDurationType.totalDuration(parsedText.stripped(), pageDuration))

        var forceSend = false
        val newOptions = entry.options.filter { it.criteria.matches(player, this.context) }
        if (newOptions != usableOptions) {
            usableOptions = newOptions
            selectedIndex = 0
            forceSend = true
        }

        // No options? End immediately
        if (usableOptions.isEmpty() && !pages.hasNext) {
            animationComplete = true
            state = MessengerState.FINISHED
            return
        }

        val refreshDue = if (hudEnabled) (playTime - lastHudSentAt).toMillis() >= 1_000L
            else playTime.toTicks() % 100 == 0L
        if (!refreshDue && completedAnimation && !isFirst && !forceSend) {
            // throttle message updates
            return
        }
        displayMessage(playTime)
    }

    // --------------------- Display/UI helpers ---------------------
    private fun displayMessage(playTime: Duration) {
        val rawText = parsedText.stripped()
        if (pages.hasNext && !hudEnabled) {
            completedAnimation = playTime >= totalDuration
            player.sendSpokenDialogue(parsedText, speakerDisplayName, pageDuration, playTime, false,
                pages.current.recap, pages.hint)
            return
        }

        val typePercentage =
            if (pageDuration.isZero) 1.0
            else typingDurationType.calculatePercentage(playTime, pageDuration, rawText)

        if (hudEnabled) {
            displayHud(playTime, rawText, typePercentage)
            return
        }

        val resultingLines = rawText.limitLineLength(optionMaxLineLength).lineCount
        val text = parsedText.asPartialFormattedMini(
            typePercentage,
            minLines = resultingLines,
            padding = "",
            maxLineLength = optionMaxLineLength
        )

        val message = optionFormat.asMiniWithResolvers(
            Placeholder.parsed("speaker", speakerDisplayName),
            Placeholder.component("text", pages.current.present(text)),
            Placeholder.component("options", formatOptions(rawText)),
        )

        val component = player.chatHistory.composeDarkMessage(message)
        player.sendMessage(component)
    }

    private fun displayHud(playTime: Duration, rawText: String, typePercentage: Double) {
        val typingDuration = typingDurationType.totalDuration(rawText, pageDuration)
        val timeAfterTyping = (playTime - typingDuration).toMillis().coerceAtLeast(0L)
        val limit = if (delayOptionShow <= 0) 4 else (timeAfterTyping / delayOptionShow).toInt().coerceIn(0, 4)
        completedAnimation = if (pages.hasNext) playTime >= totalDuration else limit >= min(4, usableOptions.size)
        val choices = if (pages.hasNext) emptyList() else usableOptions.mapIndexed { index, option ->
            HudChoice(
                OptionMarks.decorate(
                    player,
                    DepartedLang.tr(player, option.text.get(player)).parsePlaceholders(player),
                    option in pickedOptions,
                    OptionMarks.isOptional(entry, option),
                ).asMini(),
                index,
            )
        }
        val body = pages.current.body
        player.showDialogueHud(DialogueHudRenderer.render(
            speaker = speakerDisplayName.asMini(),
            body = body,
            revealedCharacters = pages.current.revealedCharacters(typePercentage),
            choices = choices,
            selectedIndex = selectedIndex,
            shownChoices = if (pages.hasNext) 0 else limit,
            hint = (DepartedLang.tr(player,
                if (pages.hasNext) "<gold>Jump / Shift</gold><gray> to continue</gray>"
                else "<gold>WASD / Scroll</gold><gray> choose  </gray><gold>Jump / Shift</gold><gray> select</gray>",
            ) + "<gray>${pages.hint}</gray>").asMini(),
            elapsedMillis = (playTime - selectionChangedAt).toMillis(),
            responseHeader = DepartedLang.tr(player, "Your response").asMini()
                .colorIfAbsent(net.kyori.adventure.text.format.NamedTextColor.GOLD),
            completedBodyMillis = timeAfterTyping,
            portrait = hudPortrait?.shown ?: entry.npcSpeaker.isNotBlank(),
        ))
        lastHudSentAt = playTime
    }

    private fun formatOptions(rawText: String): Component {
        val around = usableOptions.around(selectedIndex, 1, 2)

        val lines = mutableListOf<Component>()

        val typingDuration = typingDurationType.totalDuration(rawText, pageDuration)
        val timeAfterTyping = playTime - typingDuration
        val limitedOptions = (timeAfterTyping.toMillis() / delayOptionShow).toInt().coerceAtLeast(0)

        val maxOptions = min(4, around.size)
        val showingOptions = min(maxOptions, limitedOptions)

        completedAnimation = maxOptions == showingOptions

        for (i in 0 until showingOptions) {
            val option = around[i]
            val isSelected = selected == option

            val prefix = if (isSelected) selectedPrefix
            else if (i == 0 && selectedIndex > 1 && usableOptions.size > 4) upPrefix
            else if (i == 3 && selectedIndex < usableOptions.size - 3 && usableOptions.size > 4) downPrefix
            else unselectedPrefix

            val format = if (isSelected) selectedOption else unselectedOption
            lines += format.asMiniWithResolvers(
                Placeholder.parsed("prefix", prefix),
                Placeholder.parsed(
                    "option_text",
                    OptionMarks.decorate(
                        player,
                        DepartedLang.tr(player, option.text.get(player)).parsePlaceholders(player),
                        option in pickedOptions,
                        OptionMarks.isOptional(entry, option),
                    )
                )
            )
        }

        for (i in showingOptions until maxOptions) {
            lines += Component.text(" \n")
        }

        return Component.join(JoinConfiguration.noSeparators(), lines)
    }

    private fun moveSelection(delta: Int) {
        if (pages.hasNext) return
        val size = usableOptions.size
        if (size <= 1) return
        var newIndex = (selectedIndex + delta) % size
        while (newIndex < 0) newIndex += size
        selectedIndex = newIndex
    }

    // --------------------- Scheduler helper ---------------------
    private fun pluginHost(): JavaPlugin {
        (Bukkit.getPluginManager().getPlugin("PacketEvents") as? JavaPlugin)?.let { return it }
        (Bukkit.getPluginManager().getPlugin("packetevents") as? JavaPlugin)?.let { return it }
        Bukkit.getPluginManager().plugins.firstOrNull { it is JavaPlugin }?.let { return it as JavaPlugin }
        throw IllegalStateException("No JavaPlugin found to schedule tasks")
    }
    private fun runSync(task: () -> Unit) {
        Bukkit.getScheduler().runTask(pluginHost(), Runnable { task() })
    }

    // --------------------- Mount control ---------------------
    // The control mount is SHARED across every dialogue node (option AND spoken) of a conversation
    // via DialogueMountControl, so the player stays continuously seated and never bobs. This node
    // claims it (creating it if first) and adds the WASD packet listener on top.
    private fun startMountControl() {
        runSync {
            val claim = DialogueMountControl.claim(player)
            mount = claim.stand
            preMountLoc = claim.anchor

            if (hasPacketEvents) registerPacketEventsListener() else {
                player.sendMessage(Component.text("WASD menu requires PacketEvents; Jump/Shift will still confirm."))
            }
        }
    }

    private fun stopMountControl() {
        unregisterPacketEventsListener()
        mount = null
        preMountLoc = null
        runSync { DialogueMountControl.release(player) }
    }

    private fun registerPacketEventsListener() {
        if (packetListener != null) return

        packetListener = object : PacketListenerAbstract(PacketListenerPriority.HIGHEST) {
            override fun onPacketReceive(event: PacketReceiveEvent) {
                val type = event.packetType
                if (type != PacketType.Play.Client.STEER_VEHICLE &&
                    type != PacketType.Play.Client.PLAYER_INPUT) return

                val user = event.user ?: return
                if (user.uuid != player.uniqueId) return
                if (state != MessengerState.RUNNING) return

                val m = mount ?: return
                if (!m.isValid || player.vehicle != m) return

                // Extract inputs depending on the packet actually received
                var forward = 0.0f
                var sideways = 0.0f
                var confirm = false

                when (type) {
                    PacketType.Play.Client.STEER_VEHICLE -> {
                        val w = WrapperPlayClientSteerVehicle(event)
                        sideways = w.sideways           // A (-) … D (+)
                        forward = w.forward             // S (-) … W (+)
                        confirm = w.isJump || w.isUnmount   // SPACE or SHIFT
                    }
                    PacketType.Play.Client.PLAYER_INPUT -> {
                        val w = WrapperPlayClientPlayerInput(event)
                        if (w.isLeft) sideways = -1.0f
                        else if (w.isRight) sideways = 1.0f
                        else sideways = 0f
                        if (w.isForward) forward = 1.0f
                        else if (w.isBackward) forward = -1.0f
                        else forward = 0f
                        confirm = w.isJump || w.isShift // SPACE or SHIFT
                    }
                    else -> return
                }

                val now = System.currentTimeMillis()
                event.isCancelled = true // always cancel the packet
                // Confirm → close & clean up (cancel only the current packet)
                if (confirm) {
                    runSync { confirmAndClose() }
                    return
                }

                // WASD navigation (dominant axis), debounce repeats
                if (now >= nextInputAtMs && usableOptions.size > 1) {
                    var acted = false
                    if (kotlin.math.abs(forward) >= kotlin.math.abs(sideways)) {
                        if (forward > steerDeadzone) {      // W → Up
                            moveSelection(-1); acted = true
                        } else if (forward < -steerDeadzone) { // S → Down
                            moveSelection(+1); acted = true
                        }
                    } else {
                        if (sideways < -steerDeadzone) {    // A → Up
                            moveSelection(-1); acted = true
                        } else if (sideways > steerDeadzone) { // D → Down
                            moveSelection(+1); acted = true
                        }
                    }
                    if (acted) {
                        nextInputAtMs = now + inputCooldownMs
                        runSync { displayMessage(playTime) }
                    }
                }
            }

        }

        PacketEvents.getAPI().eventManager.registerListener(packetListener!!)
    }

    private fun unregisterPacketEventsListener() {
        packetListener?.let {
            try {
                PacketEvents.getAPI().eventManager.unregisterListener(it)
            } catch (_: Throwable) {}
        }
        packetListener = null
    }

    private fun confirmAndClose() {
        if (state != MessengerState.RUNNING) return
        if (animationComplete && pages.advance()) {
            startPage(!voiceActor.isNullOrBlank())
            return
        }
        // If requested, stop any ongoing voice first
        if (cutVoice == true) {
            runSync { Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "stoptalk ${player.name}") }
        }
        // NOTE: do NOT release the mount here. When the text is still typing, completeOrFinish() only
        // finishes the ANIMATION (the node stays RUNNING) — releasing the mount then would tear the
        // stand down mid-dialogue (the deferred teardown fires because nothing reclaims it), and the
        // player, still in an active dialogue with no stand, would walk free. The mount is tied to the
        // messenger lifecycle instead: claimed in init(), released in dispose() when the node truly ends.
        // Only a confirm on the finished animation actually picks the option.
        if (animationComplete) selected?.let { OptionMarks.markPicked(player, entry, it) }
        completeOrFinish()
    }

    // --------------------- Safety nets / fallback movement lock ---------------------
    @EventHandler
    private fun onPlayerJump(e: PlayerJumpEvent) {
        if (e.player.uniqueId != player.uniqueId) return
        if (state != MessengerState.RUNNING) return
        val m = mount ?: return
        if (player.vehicle != m) return
        // Use Jump as confirm; prevent actual motion
        e.isCancelled = true
        confirmAndClose()
    }

    @EventHandler
    private fun onSneak(e: PlayerToggleSneakEvent) {
        if (e.player.uniqueId != player.uniqueId) return
        if (state != MessengerState.RUNNING) return
        val m = mount ?: return
        if (player.vehicle != m) return
        if (!e.isSneaking) return
        e.isCancelled = true
        confirmAndClose()
    }

    // Scroll-wheel navigation: while the dialogue is up, hotbar scrolling moves the selection
    // instead of changing slots. Works even for players whose vehicle input packets never arrive,
    // so it doubles as the fallback for the WASD-less cases. Wrap-aware: 8 -> 0 is one step down,
    // 0 -> 8 one step up.
    @EventHandler
    private fun onItemHeld(e: org.bukkit.event.player.PlayerItemHeldEvent) {
        if (e.player.uniqueId != player.uniqueId) return
        if (state != MessengerState.RUNNING) return
        if (mount == null) return
        e.isCancelled = true
        if (usableOptions.size <= 1) return
        var delta = e.newSlot - e.previousSlot
        if (delta > 4) delta -= 9
        if (delta < -4) delta += 9
        if (delta == 0) return
        moveSelection(if (delta > 0) 1 else -1)
        displayMessage(playTime)
    }

    @EventHandler
    private fun onPlayerMove(event: PlayerMoveEvent) {
        if (event.player.uniqueId != player.uniqueId) return
        if (state != MessengerState.RUNNING) return
        val m = mount
        // If we've lost the mount (dismounted/drifted), snap the player back to their mount point
        // instead of letting them wander; keep look direction.
        if (m == null || event.player.vehicle != m) {
            val anchor = preMountLoc ?: return
            val to = event.to ?: return
            if (to.x == anchor.x && to.y == anchor.y && to.z == anchor.z) return
            event.to = anchor.clone().apply {
                yaw = to.yaw
                pitch = to.pitch
            }
        }
    }

    // Veto the vanilla shift-to-dismount while the dialogue mount is held. SHIFT is both our
    // "confirm" key and Minecraft's dismount key, so spamming it (or pressing it before the
    // options finish animating in) used to throw the player off the mount. Cancelling keeps them
    // seated; onSneak still fires the confirm.
    @EventHandler
    private fun onDismount(e: org.bukkit.event.entity.EntityDismountEvent) {
        if (e.entity.uniqueId != player.uniqueId) return
        val held = DialogueMountControl.heldStand(player) ?: return
        if (e.dismounted == held) e.isCancelled = true
    }

    override fun dispose() {
        super.dispose()
        if (hudEnabled) player.clearDialogueHud()
        hudPortrait?.dispose()
        talkIndicator.dispose()
        confirmationKeyHandler?.dispose()
        confirmationKeyHandler = null
        NpcNodController.stop(nodNpcId, player)
        stopMountControl()
    }
}
