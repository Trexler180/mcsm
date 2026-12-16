package com.mcsm.helper.forge;

import com.mcsm.helper.core.LinkConfig;
import com.mcsm.helper.core.Messages;
import com.mcsm.helper.minecraft.ServerSession;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent.ServerTickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.common.Mod;

@Mod("mcsm_helper")
public final class ForgeHelper {
	public ForgeHelper() {
		LinkConfig.fromEnvironment().ifPresent(config -> {
			String version = MinecraftForge.class.getPackage().getImplementationVersion();
			ServerSession session = new ServerSession(config, "forge", version);
			ServerStartedEvent.BUS.addListener(event -> session.start(event.getServer()));
			ServerStoppingEvent.BUS.addListener(event -> session.stop());
			ServerTickEvent.Post.BUS.addListener(event -> session.tick());
			PlayerEvent.PlayerLoggedInEvent.BUS.addListener(event ->
					session.player(Messages.EVENT_PLAYER_JOIN, event.getEntity()));
			PlayerEvent.PlayerLoggedOutEvent.BUS.addListener(event ->
					session.player(Messages.EVENT_PLAYER_LEAVE, event.getEntity()));
			LivingDeathEvent.BUS.addListener(false, event ->
					session.player(Messages.EVENT_PLAYER_DEATH, event.getEntity()));
		});
	}
}
