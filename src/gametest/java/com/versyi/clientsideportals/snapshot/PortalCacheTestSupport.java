package com.versyi.clientsideportals.snapshot;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

import java.nio.file.Path;

/** Resolves the same scoped cache directory the live client code uses. */
final class PortalCacheTestSupport {
    private PortalCacheTestSupport() {}

    static Path cacheDirectory(ClientGameTestContext context) {
        return context.computeOnClient(client -> {
            var scope = PortalCacheScope.current(client);
            if (scope == null) throw new AssertionError("Test world has no portal cache scope");
            return scope.directory();
        });
    }

    static Path endRoutesDirectory(ClientGameTestContext context) {
        return cacheDirectory(context).resolve("end-routes");
    }
}
