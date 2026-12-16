package com.mcsm.helper.fabric;

import com.mcsm.helper.core.LinkClient;
import com.mcsm.helper.core.LinkConfig;
import com.mcsm.helper.core.Messages;
import com.mcsm.helper.minecraft.ServerSession;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import java.util.function.Consumer;

/** Fabric API events shared by the Fabric and Quilt entrypoints. */
public final class FabricAdapter {
	private FabricAdapter() {}

	public static void install(LinkConfig config, String loader, String version, Consumer<LinkClient> started) {
		ServerSession session = new ServerSession(config, loader, version);
		ServerLifecycleEvents.SERVER_STARTED.register(server -> started.accept(session.start(server)));
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			session.stop();
			started.accept(null);
		});
		ServerTickEvents.END_SERVER_TICK.register(server -> session.tick());
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) ->
				session.player(Messages.EVENT_PLAYER_JOIN, handler.player));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
				session.player(Messages.EVENT_PLAYER_LEAVE, handler.player));
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) ->
				session.player(Messages.EVENT_PLAYER_DEATH, entity));
	}
}
