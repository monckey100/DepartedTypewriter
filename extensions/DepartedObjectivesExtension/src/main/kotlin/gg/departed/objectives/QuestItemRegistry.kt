package gg.departed.objectives

import com.departed.storage.api.QuestItems
import com.typewritermc.basic.entries.action.ConsoleCommandActionEntry
import com.typewritermc.basic.entries.action.RemoveItemActionEntry
import com.typewritermc.basic.entries.fact.InventoryItemCountFact
import com.typewritermc.basic.itemcore.ItemCoreBridge
import com.typewritermc.core.entries.Query
import com.typewritermc.core.extension.Initializable
import com.typewritermc.core.extension.annotations.Singleton
import com.typewritermc.engine.paper.entry.entries.Var
import com.typewritermc.engine.paper.entry.entries.get
import com.typewritermc.engine.paper.logger
import com.typewritermc.engine.paper.plugin
import com.typewritermc.engine.paper.utils.item.CustomItem
import com.typewritermc.engine.paper.utils.item.Item
import com.typewritermc.engine.paper.utils.item.SerializedItem
import com.typewritermc.engine.paper.utils.item.components.ItemMaterialComponent
import com.typewritermc.engine.paper.utils.item.components.ItemNameComponent
import com.typewritermc.engine.paper.utils.item.components.ItemPDCComponent
import com.typewritermc.engine.paper.utils.item.components.pdcTypes.StringPdcData
import com.typewritermc.engine.paper.utils.plainText
import com.typewritermc.engine.paper.utils.server
import com.typewritermc.engine.paper.utils.stripped
import dev.departed.itemcore.api.ItemCore
import org.bukkit.Material
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.server.PluginEnableEvent
import org.bukkit.plugin.ServicePriority

private const val STORAGE = "DepartedStorage"

/** `dic take <player> <item id> <amount>` in a command entry: the quest takes that item. */
private val DIC_TAKE = Regex("""\bdic take \S+ (\S+)""")

/**
 * Tells DepartedStorage which items quests count or take, so its Sell Junk button (and the composter, which takes
 * junk only) never takes an item a quest asks for (owner 2026-12-27: Sell Junk sold players' quest items).
 *
 * The list is read from the pages themselves on every load and reload: every item matcher of an inventory count fact,
 * a remove item action, a quest hand-off, a collect or consume objective, and every `dic take` of a command entry.
 * A new quest is covered the moment its page is loaded; nothing is listed by hand.
 *
 * An item is known by its DepartedItemCore id (`drop/orcgrunttusk`, `minecraft:rabbit_hide`) or, for a matcher that
 * only names it, by its plain name. DepartedStorage reads the list through Bukkit's ServicesManager whenever it
 * judges an item, so the order the two plugins enable in does not matter. A reload replaces the list in one step:
 * the old one stays in place until the new one is registered.
 */
@Singleton
class QuestItemRegistry : Initializable, Listener {
    @Volatile
    private var ids: Set<String> = emptySet()

    @Volatile
    private var names: Set<String> = emptySet()

    override suspend fun initialize() {
        collect()
        server.pluginManager.registerEvents(this, plugin)
        publish()
        logger.info("[quest items] ${ids.size} item ids and ${names.size} item names are kept out of Sell Junk")
    }

    override suspend fun shutdown() {
        HandlerList.unregisterAll(this)
    }

    @EventHandler
    fun onStorageEnable(event: PluginEnableEvent) {
        if (event.plugin.name == STORAGE) publish()
    }

    private fun publish() {
        if (server.pluginManager.isPluginEnabled(STORAGE)) StorageQuestItems.publish(ids, names)
    }

    private fun collect() {
        val ids = HashSet<String>()
        val names = HashSet<String>()
        fun add(item: Var<Item>) = item.get(null, null)?.let { keys(it, ids, names) }

        Query.find<InventoryItemCountFact>().forEach { add(it.item) }
        Query.find<RemoveItemActionEntry>().forEach { add(it.item) }
        Query.find<QuestItemHandoffActionEntry>().forEach { add(it.item) }
        Query.find<ConsumeItemObjectiveEntry>().forEach { add(it.item) }
        Query.find<CollectItemObjectiveEntry>().forEach { entry ->
            if (entry.anyOfMaterials.isEmpty()) add(entry.item)
            else entry.anyOfMaterials.forEach { ids += vanillaId(it) }
        }
        Query.find<QuestItemsHandoffActionEntry>().forEach { entry ->
            entry.requirements.forEach {
                if (it.name.isBlank()) ids += it.itemId.trim().lowercase() else names += nameKey(it.name)
            }
        }
        Query.find<ConsoleCommandActionEntry>().forEach { entry ->
            val command = entry.command.get(null, null) ?: return@forEach
            DIC_TAKE.findAll(command).forEach { ids += it.groupValues[1].lowercase() }
        }
        ids.remove("")
        names.remove("")
        this.ids = ids
        this.names = names
    }

    /** The id a matcher names, else the name it names, else its material as a plain vanilla item. */
    private fun keys(item: Item, ids: MutableSet<String>, names: MutableSet<String>) {
        when (item) {
            is SerializedItem -> {
                val stack = item.build(null, null)
                if (stack.type.isAir) return
                val id = if (ItemCoreBridge.active) ItemCore.get().items().view(stack).id() else null
                if (id != null) ids += id.value() else names += nameKey(stack.effectiveName().plainText())
            }

            is CustomItem -> {
                var id: String? = null
                var name: String? = null
                var material: Material? = null
                for (component in item.components) {
                    when (component) {
                        is ItemPDCComponent -> {
                            val value = (component.data.get(null, null) as? StringPdcData)?.value?.trim()
                            if (value.isNullOrEmpty()) continue
                            when (component.dataKey.get(null, null)?.trim()?.lowercase()) {
                                "departed:id" -> id = value
                                "departeditems:internal_id" -> id = "gear/$value"
                                "departedcooking:dish_recipe" -> id = "dish/$value"
                                "departedcooking:potion_id" -> id = "potion/$value"
                            }
                        }

                        is ItemNameComponent -> name = component.name.get(null, null)
                        is ItemMaterialComponent -> material = component.material.get(null, null)
                        else -> {}
                    }
                }
                when {
                    id != null -> ids += id.lowercase()
                    !name.isNullOrBlank() -> names += nameKey(name)
                    material != null && !material.isAir -> ids += vanillaId(material)
                }
            }
        }
    }

    private fun vanillaId(material: Material): String = "minecraft:${material.key.key}"

    /** The form DepartedStorage names an item in: plain, lower case, single spaces. */
    private fun nameKey(name: String): String = name.stripped().replace(Regex("\\s+"), " ").trim().lowercase()
}

/** The only code that touches DepartedStorage's classes; reached only while that plugin is enabled. */
private object StorageQuestItems {
    fun publish(ids: Set<String>, names: Set<String>) {
        val services = server.servicesManager
        val taken = QuestItems { id, name -> (id != null && id in ids) || (name.isNotEmpty() && name in names) }
        val old = services.getRegistrations(plugin).filter { it.service == QuestItems::class.java }
        services.register(QuestItems::class.java, taken, plugin, ServicePriority.Normal)
        old.forEach { services.unregister(QuestItems::class.java, it.provider) }
    }
}
