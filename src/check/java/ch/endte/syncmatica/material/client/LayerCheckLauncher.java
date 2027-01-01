package ch.endte.syncmatica.material.client;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.launch.knot.Knot;

/** Load mapped game classes with Fabric access fixes, without starting a graphical client. */
public final class LayerCheckLauncher {
    public static void main(String[] args) throws Exception {
        var loader = new Knot(EnvType.CLIENT);
        var target = loader.init(new String[0]);
        loader.addToClassPath(java.nio.file.Paths.get(LayerCheckLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        loader.addToClassPath(java.nio.file.Paths.get(LayerGeometry.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        target.loadClass("ch.endte.syncmatica.material.client.LayerCheck").getMethod("main",String[].class)
            .invoke(null,(Object)args);
    }
}
