package com.mcsm.helper.neoforge;

import com.mcsm.helper.core.LinkConfig;
import com.mcsm.helper.core.Messages;
import com.mcsm.helper.minecraft.ServerSession;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.api.distmarker.Dist;

@Mod(value = "mcsm_helper", dist = Dist.DEDICATED_SERVER)
public final class NeoForgeHelper {
	public NeoForgeHelper() {
		LinkConfig.fromEnvironment().ifPresent(config -> {
			String version = NeoForge.class.getPackage().getImplementationVersion();
			ServerSession session = new ServerSession(config, "neoforge", version);
			NeoForge.EVENT_BUS.addListener(ServerStartedEvent.class, event -> session.start(event.getServer()));
			NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, event -> session.stop());
			NeoForge.EVENT_BUS.addListener(ServerTickEvent.Post.class, event -> session.tick());
			NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedInEvent.class, event ->
					session.player(Messages.EVENT_PLAYER_JOIN, event.getEntity()));
			NeoForge.EVENT_BUS.addListener(PlayerEvent.PlayerLoggedOutEvent.class, event ->
					session.player(Messages.EVENT_PLAYER_LEAVE, event.getEntity()));
			NeoForge.EVENT_BUS.addListener(LivingDeathEvent.class, event ->
					session.player(Messages.EVENT_PLAYER_DEATH, event.getEntity()));
		});
	}
}
