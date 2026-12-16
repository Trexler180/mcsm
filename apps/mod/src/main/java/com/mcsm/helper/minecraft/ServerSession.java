package com.mcsm.helper.minecraft;

import com.mcsm.helper.core.LinkClient;
import com.mcsm.helper.core.LinkConfig;
import com.mcsm.helper.core.Messages;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Properties;

/** One server lifetime, owned and called by the loader on the main thread. */
public final class ServerSession {
	private static final Logger LOG = LoggerFactory.getLogger("mcsm-helper");
	private final LinkConfig config;
	private final String loader;
	private final String loaderVersion;
	private MinecraftAdapter adapter;
	private LinkClient client;

	public ServerSession(LinkConfig config, String loader, String loaderVersion) {
		this.config = config;
		this.loader = loader;
		this.loaderVersion = loaderVersion == null ? "unknown" : loaderVersion;
	}

	public LinkClient start(MinecraftServer server) {
		if (client != null) return client;
		Properties build = new Properties();
		try (var in = ServerSession.class.getResourceAsStream("/mcsm-helper.properties")) {
			if (in == null) throw new IOException("Missing helper metadata");
			build.load(in);
		} catch (IOException e) {
			LOG.warn("Cannot identify MCSM helper build", e);
			return null;
		}
		if (!build.getProperty("minecraft").equals(server.getServerVersion())) {
			LOG.warn("MCSM helper does not support this Minecraft version");
			return null;
		}
		adapter = new MinecraftAdapter(server, build.getProperty("version"), loader, loaderVersion, LOG);
		client = new LinkClient(config, adapter, new MinecraftAdapter.Slf4jLogger(LOG));
		client.start();
		client.enqueueEvent(Messages.Event.simple(Messages.EVENT_SERVER_READY));
		return client;
	}

	public void stop() {
		if (client == null) return;
		client.enqueueEvent(Messages.Event.simple(Messages.EVENT_SERVER_STOPPING));
		client.stop();
		client = null;
		adapter = null;
	}

	public void tick() {
		if (adapter != null) adapter.tick();
	}

	public void player(String kind, LivingEntity entity) {
		if (client == null || !(entity instanceof ServerPlayer player)) return;
		String message = null;
		if (Messages.EVENT_PLAYER_DEATH.equals(kind)) {
			try {
				message = player.getCombatTracker().getDeathMessage().getString();
			} catch (RuntimeException ignored) {
				message = "";
			}
		}
		player(kind, player.getUUID().toString(), player.getName().getString(), message);
	}

	public void player(String kind, String uuid, String name, String message) {
		if (client == null) return;
		Messages.Event event = Messages.Event.player(kind, uuid, name);
		event.message = message;
		client.enqueueEvent(event);
	}
}
