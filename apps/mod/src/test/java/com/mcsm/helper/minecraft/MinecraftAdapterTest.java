package com.mcsm.helper.minecraft;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MinecraftAdapterTest {
	@Test
	void metadataMatchesTheGameOnTheTestClasspath() throws Exception {
		JsonObject mod = resource(MinecraftAdapter.class, "/fabric.mod.json");
		String game = resource(MinecraftServer.class, "/version.json").get("id").getAsString();
		assertEquals(System.getProperty("mcsm.minecraft"), game);
		assertEquals(System.getProperty("mcsm.version"), mod.get("version").getAsString());
		String requirement = mod.getAsJsonObject("depends").get("minecraft").getAsString();
		assertEquals("=" + game, requirement);
		VersionPredicate predicate = VersionPredicate.parse(requirement);
		assertTrue(predicate.test(Version.parse(game)));
		assertFalse(predicate.test(Version.parse(game + ".1")));
		assertFalse(predicate.test(Version.parse(game + "-rc-1")));
	}

	private static JsonObject resource(Class<?> owner, String path) throws IOException {
		try (var reader = new InputStreamReader(owner.getResourceAsStream(path), StandardCharsets.UTF_8)) {
			return JsonParser.parseReader(reader).getAsJsonObject();
		}
	}

	@Test
	void rejectedCommandKeepsOutputWithoutReportingSuccess() {
		var capture = new MinecraftAdapter.CommandCapture();
		capture.sendSystemMessage(Component.literal("Unknown command"));
		assertEquals(List.of("Unknown command"), capture.result().output());
		assertFalse(capture.result().success());
		capture.onFailure();
		assertFalse(capture.result().success());
	}

	@Test
	void successfulZeroResultSurvivesOtherFailedBranches() {
		var capture = new MinecraftAdapter.CommandCapture();
		capture.onSuccess(0);
		capture.onFailure();
		assertTrue(capture.result().success());
	}
}
