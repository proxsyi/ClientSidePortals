package com.versyi.clientsideportals.compat;

import com.mojang.blaze3d.systems.RenderSystem;
import com.versyi.clientsideportals.transition.PortalTransitions;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Pinned, local-only A/B. Only one constructor can borrow shader objects; programs are never reused. */
public final class IrisScopedStageTrial {
    private static final int MAX_STAGES = 128, MAX_SOURCE_CHARS = 4 * 1024 * 1024, MAX_PROGRAMS = 512;
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private static long overworldWitnesses, netherWitnesses;

    private record Key(String stage, String finalSource) {}
    private record Context(Thread thread, long handle, long window, GLCapabilities capabilities, Object device) {
        static Context current() {
            if (!RenderSystem.isOnRenderThread()) return null;
            long handle = SDLVideo.SDL_GL_GetCurrentContext(), window = SDLVideo.SDL_GL_GetCurrentWindow();
            if (handle == 0 || window == 0) return null;
            try {
                var capabilities = GL.getCapabilities();
                var device = RenderSystem.getDevice();
                // RenderPearl exposes a frontend device; check its actual backend via the API.
                if (!capabilities.OpenGL20 || !"OpenGL".equals(device.getDeviceInfo().backendName())) return null;
                return new Context(Thread.currentThread(), handle, window, capabilities, device);
            } catch (IllegalStateException ignored) {
                return null;
            }
        }

        boolean active() {
            return Thread.currentThread() == thread && RenderSystem.isOnRenderThread()
                    && SDLVideo.SDL_GL_GetCurrentContext() == handle && SDLVideo.SDL_GL_GetCurrentWindow() == window
                    && GL.getCapabilities() == capabilities && RenderSystem.getDevice() == device;
        }
    }

    private static final class Scope {
        final Context context;
        final Map<Key, Integer> compiled = new HashMap<>();
        final Set<Integer> owned = new HashSet<>();
        final Set<Integer> programs = new HashSet<>();
        int chars, hits, skipDeletes, createdPrograms, linkedPrograms;
        Scope(Context context) { this.context = context; }

        void requireCurrentContext() {
            if (!context.active()) throw new IllegalStateException("Iris stage trial lost its exact render context");
        }
    }

    private IrisScopedStageTrial() {}

    public static boolean enabled() { return Boolean.getBoolean("clientSidePortals.trialIrisScopedStages"); }

    public static Object construct(Object destination, Supplier<Object> factory) {
        if (!enabled() || !PortalTransitions.hasArrivalReloadPacketTrace() || CURRENT.get() != null)
            return factory.get();
        Context ctx = Context.current();
        if (ctx == null) return factory.get();
        Scope scope = new Scope(ctx);
        CURRENT.set(scope);
        boolean constructedIris = false;
        try {
            var result = factory.get();
            constructedIris = result != null && result.getClass().getName()
                    .equals("net.irisshaders.iris.pipeline.IrisRenderingPipeline");
            return result;
        } finally {
            CURRENT.remove(); // This is always cleared, even when upstream falls back.
            finish(scope, String.valueOf(destination), constructedIris);
        }
    }

    public static int lookup(Object stage, String source) {
        Scope scope = CURRENT.get();
        if (scope == null || source == null) return -1;
        scope.requireCurrentContext();
        Integer shader = scope.compiled.get(new Key(((Enum<?>) stage).name(), source));
        if (shader == null) return -1;
        // By construction none should ever be marked/deleted under our guard.
        // Bail out of the witness if another hook has modified an owned stage.
        if (!usable(shader)) throw new IllegalStateException("Iris stage trial found an externally altered shader");
        scope.hits++;
        return shader;
    }

    public static void compiled(Object stage, String source, int shader) {
        Scope scope = CURRENT.get();
        if (scope == null || source == null || shader < 1 || scope.owned.contains(shader)) return;
        scope.requireCurrentContext();
        if (scope.compiled.size() >= MAX_STAGES || source.length() > MAX_SOURCE_CHARS - scope.chars
                || !usable(shader)) return; // Normal Iris ownership on cap/failed validation.
        var key = new Key(((Enum<?>) stage).name(), source);
        if (scope.compiled.putIfAbsent(key, shader) == null) {
            scope.owned.add(shader);
            scope.chars += source.length();
        }
    }

    private static boolean usable(int shader) {
        return GL20C.glIsShader(shader)
                && GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) != 0
                && GL20C.glGetShaderi(shader, GL20C.GL_DELETE_STATUS) == 0;
    }

    public static void beforeAttach(int program, int shader) {
        Scope scope = CURRENT.get();
        if (scope == null || !scope.owned.contains(shader)) return;
        scope.requireCurrentContext();
        if (scope.programs.size() >= MAX_PROGRAMS && !scope.programs.contains(program))
            throw new IllegalStateException("Iris stage trial exceeded its program witness budget");
        scope.programs.add(program); // Recorded before upstream actually attaches.
    }

    public static void programWitness(boolean link) {
        Scope scope = CURRENT.get();
        if (scope == null) return;
        scope.requireCurrentContext();
        if (link) scope.linkedPrograms++;
        else scope.createdPrograms++;
    }

    public static boolean normalDelete(int shader) {
        Scope scope = CURRENT.get();
        if (scope == null || !scope.owned.contains(shader)) return true;
        scope.requireCurrentContext();
        scope.skipDeletes++;
        return false; // Keep Iris's preceding detach and all program operations untouched.
    }

    private static void finish(Scope scope, String destination, boolean constructedIris) {
        scope.requireCurrentContext(); // Never detach or delete using another context/device.
        int detached = 0;
        try (var stack = MemoryStack.stackPush()) {
            // A failure/discard can bypass PartialShader.getFinally. Drop only
            // still-present attachments of our objects from proven program IDs.
            // Detaching cannot change the executable already produced by glLinkProgram.
            var count = stack.mallocInt(1);
            var shaderIds = stack.mallocInt(16);
            for (int program : scope.programs) {
                if (!GL20C.glIsProgram(program)) continue;
                int attachments = GL20C.glGetProgrami(program, GL20C.GL_ATTACHED_SHADERS);
                if (attachments <= 0) continue;
                if (attachments > shaderIds.capacity())
                    throw new IllegalStateException("Unexpected external attachments in an Iris stage trial program");
                GL20C.glGetAttachedShaders(program, count, shaderIds);
                for (int i = 0; i < count.get(0); i++) {
                    int shader = shaderIds.get(i);
                    if (scope.owned.contains(shader)) {
                        GL20C.glDetachShader(program, shader);
                        detached++;
                    }
                }
            }
        } finally {
            // One delete per owned name; GL also defers deletion safely if an
            // unexpected outside attachment remains. The witness must prove none do.
            for (int shader : scope.owned) GL20C.glDeleteShader(shader);
            scope.compiled.clear();
        }
        int remaining = 0;
        for (int shader : scope.owned) if (GL20C.glIsShader(shader)) remaining++;
        int deleted = scope.owned.size() - remaining;
        LoggerFactory.getLogger("client_side_portals").info(
                "Iris scoped stages destination={} avoided={} owned={} fresh_programs={} fresh_links={} "
                        + "normal_deletes_deferred={} orphan_detaches={} deleted={} remaining={}",
                destination, scope.hits, scope.owned.size(), scope.createdPrograms, scope.linkedPrograms,
                scope.skipDeletes, detached, deleted, remaining);
        if (remaining != 0) throw new IllegalStateException("An owned Iris shader survived trial scope cleanup");
        if (!constructedIris || scope.hits == 0 || scope.skipDeletes == 0 || scope.owned.isEmpty()
                || scope.linkedPrograms == 0 || scope.createdPrograms != scope.linkedPrograms) return;
        if (destination.equals("minecraft:overworld")) overworldWitnesses++;
        if (destination.equals("minecraft:the_nether")) netherWitnesses++;
    }

    public static long overworldWitnesses() { return overworldWitnesses; }
    public static long netherWitnesses() { return netherWitnesses; }
}
