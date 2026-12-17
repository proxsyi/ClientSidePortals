package com.versyi.clientsideportals.qaprobe;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Disposable, QA-only in-process probe. NEVER baked into the candidate jar and never
 * shipped -- it lives only in this isolated checkout's own {@code qaProbe} source set,
 * added to the classpath of the dedicated {@code runCandidateJarSmoke} Gradle run only.
 *
 * <p>Its entire job: once the real client has started, assert that the candidate mod
 * ({@code client_side_portals}) resolved its origin to the packaged, checksummed jar on
 * disk -- not to this checkout's dev-compiled classes/resources directories -- log the
 * result as a clearly separated startup signal, then stop the client so the process
 * exits unattended (no human input, no GUI automation, no screenshots).
 */
public final class QaProbeInitializer implements ClientModInitializer {
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger("csp_qa_probe");

    @Override
    public void onInitializeClient() {
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            try {
                var container = FabricLoader.getInstance().getModContainer("client_side_portals");
                if (container.isEmpty()) {
                    LOG.error("QA PROBE FAIL: client_side_portals mod is not loaded at all");
                } else {
                    List<Path> roots = container.get().getRootPaths();
                    // Jar-based mods resolve to a root inside their OWN zip filesystem
                    // (toString() is just "/"); toUri() reveals the real backing jar path
                    // on disk (jar:file:/.../ClientSidePortals-0.0.0-dev.jar!/...), while
                    // directory-based dev mods resolve to a plain filesystem path either way.
                    String joined = roots.stream().map(p -> p.toString() + " [" + p.toUri() + "]")
                            .collect(Collectors.joining("; "));
                    boolean looksLikeRealJar = roots.stream().anyMatch(p ->
                            p.toUri().toString().contains("ClientSidePortals-0.0.0-dev.jar"));
                    boolean leakedDevClasses = roots.stream().anyMatch(p -> {
                        String s = p.toUri().toString();
                        return s.contains("classes/java/client") || s.contains("resources/client");
                    });
                    LOG.info("QA PROBE: client_side_portals resolved root path(s): {}", joined);
                    if (looksLikeRealJar && !leakedDevClasses) {
                        LOG.info("QA PROBE PASS: candidate loaded from the packaged jar, dev classes absent");
                    } else {
                        LOG.error("QA PROBE FAIL: expected packaged-jar-only origin, got: {} "
                                + "(looksLikeRealJar={}, leakedDevClasses={})", joined, looksLikeRealJar, leakedDevClasses);
                    }
                }
            } finally {
                LOG.info("QA PROBE: startup check complete, stopping client unattended");
                client.stop();
            }
        });
    }
}
