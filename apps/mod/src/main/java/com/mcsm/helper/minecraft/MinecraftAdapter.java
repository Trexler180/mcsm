package com.mcsm.helper.minecraft;

import com.mcsm.helper.core.LinkClient;
import com.mcsm.helper.core.Messages;
import com.mcsm.helper.core.ServerFacade;
import net.minecraft.commands.CommandResultCallback;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.Entity;
import org.slf4j.Logger;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Native server operations shared across the deobfuscated 26.x loaders. */
final class MinecraftAdapter implements ServerFacade {
	private static final int MB = 1024 * 1024;
	private final MinecraftServer server;
	private final String modVersion;
	private final String loader;
	private final String loaderVersion;
	private final Logger log;
	private final TickStats tickStats = new TickStats();
	private final long startedAtMillis = System.currentTimeMillis();

	MinecraftAdapter(MinecraftServer server, String modVersion, String loader, String loaderVersion, Logger log) {
		this.server = server;
		this.modVersion = modVersion;
		this.loader = loader;
		this.loaderVersion = loaderVersion;
		this.log = log;
	}

	void tick() {
		tickStats.onTick();
	}

	@Override
	public String modVersion() {
		return modVersion;
	}

	@Override
	public String mcVersion() {
		return server.getServerVersion();
	}

	@Override
	public String loader() {
		return loader;
	}

	@Override
	public String loaderVersion() {
		return loaderVersion;
	}

	@Override
	public String serverBrand() {
		return server.getServerModName();
	}

	@Override
	public void submit(Runnable task) {
		// MinecraftServer is an event loop; execute() enqueues onto the server
		// thread and returns immediately.
		server.execute(task);
	}

	// ── Sampling ────────────────────────────────────────────────────────────

	@Override
	public Messages.Snapshot sampleSnapshot() {
		Messages.Snapshot snapshot = new Messages.Snapshot();
		snapshot.uptimeMs = System.currentTimeMillis() - startedAtMillis;
		snapshot.tps = sampleTps();
		snapshot.mspt = sampleMspt();
		snapshot.heap = sampleHeap();
		snapshot.gc = sampleGc();

		long totalChunks = 0;
		long totalEntities = 0;
		List<Messages.Dimension> dimensions = new ArrayList<>();

		for (ServerLevel level : server.getAllLevels()) {
			long chunks = level.getChunkSource().getLoadedChunksCount();
			long entities = countEntities(level);

			Messages.Dimension dimension = new Messages.Dimension();
			dimension.id = level.dimension().identifier().toString();
			dimension.chunks = chunks;
			dimension.entities = entities;
			dimensions.add(dimension);

			totalChunks += chunks;
			totalEntities += entities;
		}

		snapshot.dimensions = dimensions;

		Messages.Chunks chunks = new Messages.Chunks();
		chunks.loaded = totalChunks;
		snapshot.chunks = chunks;

		Messages.Entities entities = new Messages.Entities();
		entities.total = totalEntities;
		snapshot.entities = entities;

		snapshot.players = samplePlayers();
		return snapshot;
	}

	/**
	 * Counts entities in a level.
	 *
	 * <p>This is the one genuinely O(entities) step in the snapshot path. There
	 * is no public counter to read instead, so it is kept to a plain iteration
	 * with no allocation and runs only once per heartbeat (15s by default), not
	 * per tick.
	 */
	private static long countEntities(ServerLevel level) {
		long count = 0;
		for (Entity ignored : level.getAllEntities()) {
			count++;
		}
		return count;
	}

	private Messages.Tps sampleTps() {
		TickStats.Rates rates = tickStats.rates();
		Messages.Tps tps = new Messages.Tps();
		tps.m1 = round2(rates.m1());
		tps.m5 = round2(rates.m5());
		tps.m15 = round2(rates.m15());
		return tps;
	}

	private Messages.Mspt sampleMspt() {
		Messages.Mspt mspt = new Messages.Mspt();

		long[] samples = server.getTickTimesNanos();
		if (samples == null || samples.length == 0) {
			return mspt;
		}

		// Copy before sorting: the array is the server's live ring buffer.
		long[] sorted = Arrays.copyOf(samples, samples.length);
		Arrays.sort(sorted);

		// Zero entries are unfilled ring slots on a freshly started server, not
		// ticks that took no time; including them would understate MSPT.
		int firstUsed = 0;
		while (firstUsed < sorted.length && sorted[firstUsed] == 0L) {
			firstUsed++;
		}
		if (firstUsed == sorted.length) {
			return mspt;
		}

		long[] used = Arrays.copyOfRange(sorted, firstUsed, sorted.length);

		long total = 0;
		for (long value : used) {
			total += value;
		}

		mspt.avg = round2(nanosToMillis((double) total / used.length));
		mspt.p50 = round2(nanosToMillis(percentile(used, 0.50)));
		mspt.p95 = round2(nanosToMillis(percentile(used, 0.95)));
		mspt.p99 = round2(nanosToMillis(percentile(used, 0.99)));
		mspt.max = round2(nanosToMillis(used[used.length - 1]));
		return mspt;
	}

	private static double percentile(long[] sorted, double fraction) {
		if (sorted.length == 0) {
			return 0;
		}
		int index = (int) Math.ceil(fraction * sorted.length) - 1;
		return sorted[Math.max(0, Math.min(index, sorted.length - 1))];
	}

	private static Messages.Heap sampleHeap() {
		MemoryUsage usage = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
		Messages.Heap heap = new Messages.Heap();
		heap.usedMb = usage.getUsed() / MB;
		heap.committedMb = usage.getCommitted() / MB;
		// -1 means unbounded; report 0 rather than a nonsensical negative.
		heap.maxMb = usage.getMax() > 0 ? usage.getMax() / MB : 0;
		return heap;
	}

	private static Messages.Gc sampleGc() {
		Messages.Gc gc = new Messages.Gc();
		for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
			long count = bean.getCollectionCount();
			long time = bean.getCollectionTime();
			if (count > 0) {
				gc.collections += count;
			}
			if (time > 0) {
				gc.timeMs += time;
			}
		}
		return gc;
	}

	private Messages.Players samplePlayers() {
		PlayerList list = server.getPlayerList();
		Messages.Players players = new Messages.Players();
		players.online = list.getPlayerCount();
		players.max = list.getMaxPlayers();
		players.list = new ArrayList<>();

		for (ServerPlayer player : list.getPlayers()) {
			Messages.PlayerInfo info = new Messages.PlayerInfo();
			info.uuid = player.getUUID().toString();
			info.name = player.getName().getString();
			info.pingMs = player.connection.latency();
			info.dimension = player.level().dimension().identifier().toString();
			players.list.add(info);
		}
		return players;
	}

	// ── RPC operations ──────────────────────────────────────────────────────

	@Override
	public boolean kick(String name, String reason) {
		ServerPlayer player = server.getPlayerList().getPlayerByName(name);
		if (player == null) {
			return false;
		}
		String text = (reason == null || reason.isEmpty()) ? "Kicked by an operator" : reason;
		player.connection.disconnect(Component.literal(text));
		return true;
	}

	@Override
	public boolean ban(String name, String reason) {
		// Routed through the vanilla command rather than constructing a ban
		// entry directly: the command handles offline players, profile lookup
		// and persistence, and going around it is how bans end up inconsistent
		// with banned-players.json.
		String command = (reason == null || reason.isEmpty())
				? "ban " + name
				: "ban " + name + " " + reason;
		return exec(command).success();
	}

	@Override
	public boolean pardon(String name) {
		return exec("pardon " + name).success();
	}

	@Override
	public boolean whitelistAdd(String name) {
		return exec("whitelist add " + name).success();
	}

	@Override
	public boolean whitelistRemove(String name) {
		return exec("whitelist remove " + name).success();
	}

	@Override
	public List<String> whitelistList() {
		return new ArrayList<>(Arrays.asList(server.getPlayerList().getWhiteListNames()));
	}

	@Override
	public boolean op(String name) {
		NameAndId target = resolve(name);
		if (target == null) {
			return false;
		}
		server.getPlayerList().op(target);
		return true;
	}

	@Override
	public boolean deop(String name) {
		NameAndId target = resolve(name);
		if (target == null) {
			return false;
		}
		server.getPlayerList().deop(target);
		return true;
	}

	/**
	 * Resolves a name to an identity.
	 *
	 * <p>Only online players resolve reliably here: an offline lookup would need
	 * a profile cache round trip that can block. Op/deop of an offline player is
	 * therefore left to the command path.
	 */
	private NameAndId resolve(String name) {
		ServerPlayer player = server.getPlayerList().getPlayerByName(name);
		if (player == null) {
			return null;
		}
		return new NameAndId(player.getUUID(), player.getName().getString());
	}

	@Override
	public void broadcast(String message) {
		server.getPlayerList().broadcastSystemMessage(Component.literal(message), false);
	}

	@Override
	public boolean messagePlayer(String name, String message) {
		ServerPlayer player = server.getPlayerList().getPlayerByName(name);
		if (player == null) {
			return false;
		}
		player.sendSystemMessage(Component.literal(message));
		return true;
	}

	@Override
	public void save(boolean flush) {
		server.saveEverything(true, flush, false);
	}

	@Override
	public void stop() {
		server.halt(false);
	}

	@Override
	public ExecResult exec(String command) {
		CommandCapture capture = new CommandCapture();
		try {
			// 26.4 removed getDispatcher(). All 26.x versions deliver command
			// results to the source callback, including for a prefixed command.
			CommandSourceStack stack = server.createCommandSourceStack()
					.withSource(capture).withCallback(capture);
			server.getCommands().performPrefixedCommand(stack, command.trim());
			return capture.result();
		} catch (Throwable t) {
			log.debug("MCSM helper: command '{}' failed", command, t);
			capture.output.add(String.valueOf(t.getMessage()));
			return new ExecResult(capture.output, false);
		}
	}

	static final class CommandCapture implements CommandSource, CommandResultCallback {
		private final List<String> output = new ArrayList<>();
		private boolean success;

		@Override
		public void onResult(boolean successful, int value) {
			// A syntax error can produce no callback. Forked commands can
			// produce several, and a successful query can return zero.
			success |= successful;
		}

		@Override
		public void sendSystemMessage(Component message) {
			output.add(message.getString());
		}

		@Override
		public boolean acceptsSuccess() {
			return true;
		}

		@Override
		public boolean acceptsFailure() {
			return true;
		}

		@Override
		public boolean shouldInformAdmins() {
			return false;
		}

		ExecResult result() {
			return new ExecResult(output, success);
		}
	}

	private static double nanosToMillis(double nanos) {
		return nanos / 1_000_000.0d;
	}

	private static double round2(double value) {
		return Math.round(value * 100.0d) / 100.0d;
	}

	/** Adapts SLF4J to the core's tiny logging seam. */
	record Slf4jLogger(Logger delegate) implements LinkClient.Logger {
		@Override
		public void info(String message) {
			delegate.info(message);
		}

		@Override
		public void warn(String message) {
			delegate.warn(message);
		}

		@Override
		public void debug(String message) {
			delegate.debug(message);
		}
	}
}
