package com.mcsm.helper.bukkit;

import com.mcsm.helper.core.LinkConfig;
import com.mcsm.helper.core.Messages;
import com.mcsm.helper.minecraft.ServerSession;
import net.minecraft.server.MinecraftServer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;

/** Bukkit lifecycle and player events for Spigot, Paper and Purpur. */
public final class HelperPlugin extends JavaPlugin implements Listener {
	private ServerSession session;

	@Override
	public void onEnable() {
		LinkConfig.fromEnvironment().ifPresent(config -> {
			var bukkit = getServer();
			try {
				// The Bukkit interface omits tick durations and command result callbacks.
				// CraftServer exposes the 26.x dedicated server on all three platforms.
				var server = (MinecraftServer) bukkit.getClass().getMethod("getServer").invoke(bukkit);
				session = new ServerSession(config, bukkit.getName().toLowerCase(Locale.ROOT), bukkit.getVersion());
				if (session.start(server) == null) return;
				bukkit.getPluginManager().registerEvents(this, this);
				bukkit.getScheduler().runTaskTimer(this, session::tick, 1L, 1L);
			} catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
				getLogger().warning("MCSM could not access the native Minecraft server. Helper disabled.");
				bukkit.getPluginManager().disablePlugin(this);
			}
		});
	}

	@Override
	public void onDisable() {
		if (session != null) session.stop();
		session = null;
	}

	@EventHandler(priority = EventPriority.MONITOR)
	public void join(PlayerJoinEvent event) {
		send(Messages.EVENT_PLAYER_JOIN, event.getPlayer(), null);
	}

	@EventHandler(priority = EventPriority.MONITOR)
	public void quit(PlayerQuitEvent event) {
		send(Messages.EVENT_PLAYER_LEAVE, event.getPlayer(), null);
	}

	@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
	public void death(PlayerDeathEvent event) {
		send(Messages.EVENT_PLAYER_DEATH, event.getEntity(), event.getDeathMessage());
	}

	private void send(String kind, Player player, String message) {
		session.player(kind, player.getUniqueId().toString(), player.getName(), message);
	}
}
