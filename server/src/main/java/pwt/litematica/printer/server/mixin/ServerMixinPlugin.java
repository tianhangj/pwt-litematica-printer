package pwt.litematica.printer.server.mixin;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Conditional Mixin plugin for the server module.
 * QuickShulker compatibility mixins are enabled only when {@code quickshulker} is loaded.
 */
public final class ServerMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("pwt-litematica-printer-server/mixin");
    private static final String QUICKSHULKER_PACKAGE_MARKER = ".quickshulker.";

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName.contains(QUICKSHULKER_PACKAGE_MARKER)) {
            boolean loaded = FabricLoader.getInstance().isModLoaded("quickshulker");
            LOGGER.info("QuickShulker server mixin {} -> {}", mixinClassName, loaded ? "ENABLED" : "SKIPPED (quickshulker not loaded)");
            return loaded;
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
