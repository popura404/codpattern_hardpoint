package com.cdp.codpattern.hardpoint.client;

import com.cdp.codpattern.client.gui.GuiTextHelper;
import com.cdp.codpattern.client.gui.overlay.TdmHudOverlay;
import com.cdp.codpattern.compat.tacz.client.TaczClientApi;
import com.mojang.logging.LogUtils;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;

import java.lang.reflect.Method;

/** Client-only compatibility for the two distinct 0.11.0b HUDs. Resolve only once. */
final class HardpointThrowables {
    private static final Method SLOTS = resolve();
    private static boolean failed;

    private static Method resolve() {
        try {
            return TdmHudOverlay.class.getMethod("renderSharedThrowableSlots",
                    GuiGraphics.class, Font.class, int.class, int.class);
        } catch (NoSuchMethodException originalHost) {
            try {
                var type = Class.forName("com.cdp.codpattern.client.gui.overlay.TdmEquipmentHud");
                var draw = type.getDeclaredMethod("drawThrowables",
                        GuiGraphics.class, Font.class, LocalPlayer.class, int.class);
                if (draw.trySetAccessible()) return draw;
                LogUtils.getLogger().warn("Hardpoint: legacy throwable renderer inaccessible");
            } catch (ReflectiveOperationException missing) {
                LogUtils.getLogger().warn("Hardpoint: no compatible throwable renderer", missing);
            }
            return null;
        }
    }

    static void render(GuiGraphics gui, Font font, int width, int height, LocalPlayer player) {
        if (SLOTS == null || failed) return;
        try {
            if (SLOTS.getDeclaringClass() == TdmHudOverlay.class) {
                SLOTS.invoke(TdmHudOverlay.INSTANCE, gui, font, width, height);
                return;
            }
            // The legacy method draws from the right edge of a 378-unit weapon card.
            float pixel = GuiTextHelper.referenceScale() * .5f;
            float scale = Math.min(Mth.clamp(width / 1920f, .60f * pixel, 1.10f * pixel),
                    Math.min(width / 1080f, height / 620f));
            if (scale <= 0) return;
            gui.pose().pushPose();
            try {
                gui.pose().scale(scale, scale, 1);
                gui.pose().translate(Math.round(width * .9735f / scale) - 378, Math.round(height * .955f / scale), 0);
                int bottom = TaczClientApi.isGun(player.getMainHandItem()) ? -Math.round(72 / scale) : 0;
                SLOTS.invoke(null, gui, font, player, bottom);
            } finally {
                gui.pose().popPose();
            }
        } catch (ReflectiveOperationException error) {
            failed = true;
            LogUtils.getLogger().warn("Hardpoint: failed to render throwable slots", error);
        }
    }
}
