package com.cdp.codpattern.hardpoint.deploy;

import com.cdp.codpattern.app.match.deployment.DeploymentPicking.Hit;
import com.cdp.codpattern.app.match.deployment.DeploymentResult;
import com.cdp.codpattern.hardpoint.room.HardpointMap;
import com.cdp.codpattern.hardpoint.storage.HardpointDefinition.Change;
import com.cdp.codpattern.hardpoint.storage.HardpointDeployment;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;
import java.util.function.Consumer;

/** The original instrument only sees types present in both 0.11.0b builds. */
public interface HardpointInstrument {
    DeploymentResult create(ServerPlayer player, UUID operation, String name, Hit first, Hit second,
                            Consumer<DeploymentResult> complete);
    DeploymentResult save(ServerPlayer player, UUID operation, HardpointMap map, String revision,
                          HardpointDeployment replacement, Change change, Hit first, Hit second,
                          Consumer<DeploymentResult> complete);
}
