package com.cdp.codpattern.hardpoint;

import com.cdp.codpattern.app.match.ModeModules;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import net.minecraftforge.fml.common.Mod;

@Mod(HardpointAddon.MOD_ID)
public final class HardpointAddon {
    public static final String MOD_ID = "codpattern_hardpoint";
    public static final String GAME_TYPE = "hardpoint";
    public static final HardpointModeModule MODE = new HardpointModeModule();

    public HardpointAddon() {
        HardpointMap.registerPlayerRecovery();
        ModeModules.contribute(MODE);
    }
}
