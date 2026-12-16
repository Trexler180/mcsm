package com.mcsm.helper.quilt;

import com.mcsm.helper.core.LinkConfig;
import com.mcsm.helper.fabric.FabricAdapter;
import net.fabricmc.api.ModInitializer;
import org.quiltmc.loader.api.QuiltLoader;

/** Uses Quilt's Fabric compatibility layer and the Fabric API event hooks. */
public final class QuiltHelper implements ModInitializer {
	@Override
	public void onInitialize() {
		LinkConfig.fromEnvironment().ifPresent(config -> {
			String version = QuiltLoader.getModContainer("quilt_loader")
					.map(c -> c.metadata().version().raw()).orElse("unknown");
			FabricAdapter.install(config, "quilt", version, client -> {});
		});
	}
}
