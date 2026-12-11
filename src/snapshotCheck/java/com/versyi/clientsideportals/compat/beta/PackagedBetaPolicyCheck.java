package com.versyi.clientsideportals.compat.beta;

import java.nio.file.Files;

import static com.versyi.clientsideportals.compat.beta.PackagedBetaPolicy.*;

public final class PackagedBetaPolicyCheck {
    private static final String ON = "true", MC = "26.3", LOADER = "0.20.1", FABRIC = "0.169.0+26.3", SODIUM = "0.9.4+mc26.3";
    private static final String NETHER = "minecraft:the_nether", OW = "minecraft:overworld";

    public static void main(String[] args) throws Exception {
        var host = new PackagedHost(true, false, false, MC, LOADER, FABRIC, SODIUM);
        var world = new LiveHost(true, "OpenGL", true, true);
        var terrain = new Terrain(true, true, true, true, false);
        var route = new Arrival(NETHER, OW, true, true, true, true, true);
        for (String bad : new String[]{null, "", "false", "True", " true ", "1", "enabled"})
            check(!early(bad, host), "missing, off or malformed persisted value: " + bad);
        check(early(ON, host), "pinned packaged client eligible for passive observer");
        check(!early(ON, null), "host unavailable");
        check(!early(ON, new PackagedHost(false,false,false,MC,LOADER,FABRIC,SODIUM)), "not client distribution");
        check(!early(ON, new PackagedHost(true,true,false,MC,LOADER,FABRIC,SODIUM)), "development remains separate");
        check(!early(ON, new PackagedHost(true,false,true,MC,LOADER,FABRIC,SODIUM)), "Iris");
        check(!early(ON, new PackagedHost(true,false,false,"26.4",LOADER,FABRIC,SODIUM)), "Minecraft mismatch");
        check(!early(ON, new PackagedHost(true,false,false,MC,"0.20.2",FABRIC,SODIUM)), "Loader mismatch");
        check(!early(ON, new PackagedHost(true,false,false,MC,LOADER,"0.170.0+26.3",SODIUM)), "Fabric API mismatch");
        check(!early(ON, new PackagedHost(true,false,false,MC,LOADER,FABRIC,"0.9.2+mc26.3")), "Sodium mismatch");
        check(!early(ON, new PackagedHost(true,false,false,MC,LOADER,FABRIC,null)), "no Sodium");
        check(!live(ON,host,null), "early permission does not allow rendering");
        check(live(ON,host,world), "private integrated OpenGL with live native/projection proof");
        check(!live(ON,host,new LiveHost(false,"OpenGL",true,true)), "remote, LAN or no private server");
        check(!live(ON,host,new LiveHost(true,null,true,true)), "backend unavailable");
        check(!live(ON,host,new LiveHost(true,"Vulkan",true,true)), "different backend");
        check(!live(ON,host,new LiveHost(true,"OpenGL",false,true)), "no native renderer");
        check(!live(ON,host,new LiveHost(true,"OpenGL",true,false)), "no effective live projection");
        check(terrain(ON,host,world,terrain), "actual pinned opaque pass");
        check(!terrain(ON,host,world,new Terrain(false,true,true,true,false)), "old, closed, or different atlas/sampler");
        check(!terrain(ON,host,world,new Terrain(true,false,true,true,false)), "cutout or translucent");
        check(!terrain(ON,host,world,new Terrain(true,true,false,true,false)), "Fast Leaves");
        check(!terrain(ON,host,world,new Terrain(true,true,true,false,false)), "different filtering");
        check(!terrain(ON,host,world,new Terrain(true,true,true,true,true)), "frame bridge");
        check(nativePrecipitation(ON,host,world,route), "exact confirmed wet-eligible return");
        check(!arrival(ON,host,world,new Arrival(OW,NETHER,true,true,true,true,true)), "outward crossing");
        check(!arrival(ON,host,world,new Arrival("minecraft:the_end",OW,true,true,true,true,true)), "End exit");
        check(!arrival(ON,host,world,new Arrival(NETHER,OW,false,true,true,true,true)), "custom destination dimension type");
        check(!arrival(ON,host,world,new Arrival(NETHER,OW,true,false,true,true,true)), "unconfirmed transfer/landing");
        check(!arrival(ON,host,world,new Arrival(NETHER,OW,true,true,false,true,true)), "cache missing/unready");
        check(!arrival(ON,host,world,new Arrival(NETHER,OW,true,true,true,false,true)), "user disabled snapshot arrival");
        var drySetting = new Arrival(NETHER,OW,true,true,true,true,false);
        check(arrival(ON,host,world,drySetting) && !nativePrecipitation(ON,host,world,drySetting), "weather disabled independently");
        check(!nativePrecipitation(null,host,world,route), "default off with otherwise perfect environment");
        checkStartupConfig(host);
        System.out.println("Packaged local beta policy and immutable startup config checks passed (no game launched).");
    }

    private static void checkStartupConfig(PackagedHost host) throws Exception {
        var root = Files.createTempDirectory("csp-packaged-beta-");
        var config = root.resolve("config");
        var outside = root.resolve(PackagedBetaConfig.FILE);
        var file = config.resolve(PackagedBetaConfig.FILE);
        String on = CONFIG_KEY + "=true";
        try {
            Files.writeString(outside, on);
            var missing = PackagedBetaConfig.capture(root, host);
            check(!missing.passiveObserverEligible() && !Files.exists(config), "wrong dir or missing config stays off without creating directory");
            check(!PackagedBetaConfig.capture(null, host).passiveObserverEligible(), "missing config directory");
            Files.createDirectory(config);
            Files.createDirectory(file);
            check(!PackagedBetaConfig.capture(root, host).passiveObserverEligible(), "directory is not consent");
            Files.delete(file);
            Files.createSymbolicLink(file, outside);
            check(!PackagedBetaConfig.capture(root, host).passiveObserverEligible(), "outside symlink is not consent");
            Files.delete(file);
            for (String bad : new String[]{"", on + " ", " " + on, on + "\n\n", on + "\nother=true", on + "\n" + on,
                    on + "\0", "packagedLocalPortalBeta=True", "packagedLocalPortalBeta=false", "x".repeat(4096)}) {
                Files.writeString(file, bad);
                check(!PackagedBetaConfig.capture(root, host).passiveObserverEligible(), "malformed persisted setting");
            }
            Files.write(file, new byte[]{(byte) 0xff, (byte) 0xfe});
            check(!PackagedBetaConfig.capture(root, host).passiveObserverEligible(), "malformed encoding");
            for (String ending : new String[]{"", "\n", "\r\n"}) {
                Files.writeString(file, on + ending);
                var startup = PackagedBetaConfig.capture(root, host);
                check(startup.passiveObserverEligible(), "exact opted-in file");
                check(!missing.passiveObserverEligible(), "startup OFF snapshot does not hot-enable");
                check(!PackagedBetaConfig.capture(root, new PackagedHost(true,false,true,MC,LOADER,FABRIC,SODIUM))
                        .passiveObserverEligible(), "Iris cannot arm");
                Files.delete(file);
                check(startup.passiveObserverEligible(), "startup ON snapshot does not hot-disable");
                check(!PackagedBetaConfig.capture(root, host).passiveObserverEligible(), "simulated restart reads current config");
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(outside);
            Files.delete(config);
            Files.delete(root);
        }
    }

    private static void check(boolean passed, String scenario) {
        if (!passed) throw new AssertionError("Packaged beta policy: " + scenario);
    }
}
