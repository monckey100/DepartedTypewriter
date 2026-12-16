package com.typewritermc.basic.entries.cinematic

import com.typewritermc.core.utils.point.Position
import org.bukkit.Bukkit
import org.bukkit.entity.Player

/**
 * Departed: a client in the vanilla third-person view (DepartedPacks' ThirdPersonView) draws from behind and over the
 * shoulder of its camera, so a camera path point is moved that far ahead for it and the shot shows what was recorded.
 * Everyone else gets the point unchanged.
 */
internal fun Position.framedFor(player: Player): Position {
    if (!Bukkit.getPluginManager().isPluginEnabled("DepartedPacks")) return copy()
    val p = dev.departed.packs.api.ThirdPersonView.framed(player, x, y, z, yaw, pitch)
    return copy(x = p[0], y = p[1], z = p[2])
}
