package com.typewritermc.engine.paper

import org.bukkit.Bukkit
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin

/**
 * DepartedLeaf, our server fork, when this server is it. There a second server can be started beside the live one in
 * the same folder (a standby) and take over from it without a restart anyone feels (`dev.departed.leaf.Handoff`).
 * What one server at a time can hold (the panel's ports, the pages on disk) follows that hand-off. On any other server
 * there is no hand-off and the fork's classes are never named ([Api] is not loaded).
 */
object Fork {
    private val present = try {
        Class.forName("dev.departed.leaf.Handoff", false, Fork::class.java.classLoader)
        true
    } catch (_: ClassNotFoundException) {
        false
    }

    /** False on a standby until it takes over, and on a server that has handed over. */
    fun owner(): Boolean = !present || Api.owner()

    /**
     * [handOver] runs when this server gives the folder to another, on a thread of its own beside the rest of the
     * hand-over (which ends only once it has ended); [takeOver] when this server gets the folder, on the server thread.
     */
    fun handoff(plugin: Plugin, handOver: () -> Unit, takeOver: () -> Unit) {
        if (present) Api.listen(plugin, handOver, takeOver)
    }

    private object Api {
        fun owner(): Boolean = dev.departed.leaf.Handoff.owner()

        fun listen(plugin: Plugin, handOver: () -> Unit, takeOver: () -> Unit) {
            Bukkit.getPluginManager().registerEvents(object : Listener {
                @EventHandler
                fun onDemote(event: dev.departed.leaf.event.ServerDemoteEvent) = event.alongside(Runnable { handOver() })

                @EventHandler
                fun onPromote(event: dev.departed.leaf.event.ServerPromoteEvent) = takeOver()
            }, plugin)
        }
    }
}
