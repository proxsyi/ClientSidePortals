package com.versyi.clientsideportals;

import com.versyi.clientsideportals.snapshot.EndSnapshotCapture;
import com.versyi.clientsideportals.snapshot.NetherSnapshots;
import com.versyi.clientsideportals.snapshot.PreviewMeshProbe;
import com.versyi.clientsideportals.transition.PortalTransitions;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import org.slf4j.LoggerFactory;

public final class PortalClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(NetherSnapshots::tick);
        PreviewMeshProbe.register();
        PortalTransitions.register();
        EndSnapshotCapture.register();
        LoggerFactory.getLogger("client_side_portals").info(startupMessage());
    }

    private static String startupMessage() {
        return "Client Side Portals development client ready";
    }
}
