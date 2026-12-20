package dev.paralleltick.forge;

import net.minecraft.server.MinecraftServer;

/** Test-only session reset. Never part of a distributable JAR. */
public final class BenchControl {
    public static void reset(MinecraftServer server, String mode) {
        LiveSort.start(server, mode.equals("serial") ? 0 : 2, mode.equals("off") ? "off" : null);
    }
}
