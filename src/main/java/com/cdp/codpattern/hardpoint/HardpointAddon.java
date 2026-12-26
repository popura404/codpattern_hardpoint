package com.cdp.codpattern.hardpoint;

import com.cdp.codpattern.app.match.ModeModules;
import com.cdp.codpattern.app.match.extension.ModeModule;
import com.cdp.codpattern.hardpoint.deploy.HardpointDeploymentTool;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(HardpointAddon.MOD_ID)
public final class HardpointAddon {
    public static final String MOD_ID = "codpattern_hardpoint";
    public static final String GAME_TYPE = "hardpoint";
    public static final HardpointModeModule MODE = loadMode();

    private static HardpointModeModule loadMode() {
        try {
            ModeModule.class.getMethod("deploymentProviders");
            String api = "com.cdp.codpattern.app.match.deployment.api.DeploymentAccess";
            Class.forName(api, false, HardpointAddon.class.getClassLoader()).getMethod("toolPoint",
                    net.minecraft.server.level.ServerPlayer.class,
                    Class.forName(api + "$Handle", false, HardpointAddon.class.getClassLoader()),
                    com.cdp.codpattern.app.match.model.RoomId.class, String.class, String.class,
                    net.minecraft.core.BlockPos.class);
        } catch (NoSuchMethodException | ClassNotFoundException originalHost) {
            return new HardpointModeModule();
        }
        try {
            return Class.forName("com.cdp.codpattern.hardpoint.v2.HardpointV2", true, HardpointAddon.class.getClassLoader())
                    .asSubclass(HardpointModeModule.class).getConstructor().newInstance();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot initialize Hardpoint deployment provider", failure);
        }
    }

    public HardpointAddon() {
        HardpointMap.registerPlayerRecovery();
        HardpointDeploymentTool.register(FMLJavaModLoadingContext.get().getModEventBus());
        ModeModules.contribute(MODE);
    }
}
