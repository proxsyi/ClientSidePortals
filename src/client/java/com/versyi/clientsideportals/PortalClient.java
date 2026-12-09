package com.versyi.clientsideportals;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.LoggerFactory;

public final class PortalClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        LoggerFactory.getLogger("client_side_portals").info(startupMessage());
    }

    private static String startupMessage() {
        return "Client Side Portals development client ready";
    }
}
