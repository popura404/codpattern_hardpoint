package com.cdp.codpattern.hardpoint.client;

import com.cdp.codpattern.client.gui.GuiTextHelper;
import com.cdp.codpattern.client.gui.minimap.MinimapClient;
import com.cdp.codpattern.client.gui.overlay.TdmHudOverlay;
import com.cdp.codpattern.client.extension.ModeHudReplacementPolicy;
import com.cdp.codpattern.client.runtime.ModeHudReplacementPolicies;
import com.cdp.codpattern.hardpoint.HardpointAddon;
import com.cdp.codpattern.hardpoint.mixin.HardpointOpeningAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import static com.cdp.codpattern.hardpoint.client.HardpointView.*;

@Mod.EventBusSubscriber(modid = HardpointAddon.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class HardpointHud {
    private static final int BAR_WIDTH = 118;
    private static final int BAR_HEIGHT = 47;
    private static final int GAP = 6;
    private static final int PADDING = 6;
    private static final int INFO_WIDTH = BAR_WIDTH - PADDING * 2;
    private static final int FIRST_DETAIL = 25;
    private static final int SECOND_DETAIL = 36;
    private static final int SCORE_RED = 0xFF585B;
    private static final int SCORE_BLUE = 0x50A9FF;

    private HardpointHud() {}

    @SubscribeEvent
    public static void register(RegisterGuiOverlaysEvent event) {
        ModeHudReplacementPolicies.register(new ModeHudReplacementPolicy() {
            @Override public String id() { return HardpointAddon.MOD_ID; }

            @Override public boolean shouldReplaceVanillaPlayerHud() {
                var view = HardpointView.read();
                return view != null && switch (view.state.phaseKey()) {
                    case "COUNTDOWN", "WARMUP", "PLAYING", "ENDED" -> true;
                    default -> false;
                };
            }
        });
        event.registerAboveAll("hardpoint", (overlay, gui, partialTick, width, height) -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.screen != null || mc.getOverlay() != null || mc.options.hideGui) return;
            var view = HardpointView.read();
            if (view == null) return;
            String phase = view.state.phaseKey();
            var coreHud = TdmHudOverlay.INSTANCE;
            var nativeOverlay = (HardpointOpeningAccessor) coreHud;
            if ("ENDED".equals(phase)) {
                HardpointResult.render(gui, mc, view, width, height, partialTick);
                return;
            }
            boolean playing = "PLAYING".equals(phase);
            boolean opening = "COUNTDOWN".equals(phase) || "WARMUP".equals(phase);
            if (!playing && !opening) return;
            if (!mc.player.isSpectator()) {
                String team = view.value("team", "");
                if ("red".equals(team) || "blue".equals(team)) {
                    coreHud.renderSharedPlayerScreenEffects(gui, partialTick, width, height);
                    coreHud.renderSharedPlayerStatusHud(gui, mc.font, width, height, teamName(team), "red".equals(team) ? RED : BLUE);
                    HardpointThrowables.render(gui, mc.font, width, height, mc.player);
                }
            }
            if (opening) {
                nativeOverlay.hardpoint$renderOpening(gui, mc.font, width, height);
            } else {
                int feedAnchor = MinimapClient.visibleBounds(height).map(bounds -> bounds.bottom() + 4).orElse(0);
                float scale = Math.min(GuiTextHelper.referenceScale(), Math.min(width / 640f, height / 360f));
                if (scale > 0) {
                    gui.pose().pushPose();
                    try {
                        gui.pose().translate(6, feedAnchor, 0);
                        gui.pose().scale(scale, scale, 1);
                        nativeOverlay.hardpoint$renderKillFeed(gui, mc.font, Math.min(200, (int)(width * .45f / scale)),
                                (int)((height * .8f - feedAnchor) / scale));
                    } finally {
                        gui.pose().popPose();
                    }
                }
                match(gui, mc.font, view, mc.player.position(), width, height);
            }
        });
    }

    private static void match(GuiGraphics g, Font font, HardpointView view, Vec3 position, int width, int height) {
        int totalWidth = BAR_WIDTH * 2 + GAP;
        float scale = Math.min(.9f, Math.min(width / 400f, height / 240f));
        float left = (width - totalWidth * scale) / 2;
        int top = MinimapClient.visibleBounds(height)
                .filter(map -> left < map.right() + 4 && left + totalWidth * scale > map.x())
                .map(map -> map.bottom() + 4).orElse(7);
        g.pose().pushPose();
        try {
            g.pose().translate(left, top, 0);
            g.pose().scale(scale, scale, 1);
            int goal = Math.max(1, view.number("scoreLimit", 250));
            score(g, font, teamName("red"), view.number("redScore", 0), goal, 0, true, SCORE_RED);
            score(g, font, teamName("blue"), view.number("blueScore", 0), goal, BAR_WIDTH + GAP, false, SCORE_BLUE);
            objective(g, font, view, position);

            String clock = tr("match_clock", clock(seconds(view.state.remainingTimeTicks())));
            String summary = GuiTextHelper.ellipsize(font, clock + "  ·  " + tr("goal", goal), totalWidth - 12);
            int half = (font.width(summary) + 11) / 2;
            int middle = totalWidth / 2;
            g.fill(middle - half, BAR_HEIGHT + 2, middle + half, BAR_HEIGHT + 15, 0xB1111920);
            g.drawCenteredString(font, summary, middle, BAR_HEIGHT + 4, INK);
        } finally {
            g.pose().popPose();
        }
    }

    private static void objective(GuiGraphics g, Font font, HardpointView view, Vec3 position) {
        boolean opening = view.current == null && view.next != null;
        Hill point = opening ? view.next : view.current;
        String place = point == null ? tr("waiting_point") : point.label();
        String status = opening ? tr("first_point") : view.statusLabel();
        g.drawString(font, GuiTextHelper.ellipsize(font, place, INFO_WIDTH), PADDING, FIRST_DETAIL, INK, true);
        g.drawString(font, GuiTextHelper.ellipsize(font, status, INFO_WIDTH),
                PADDING, SECOND_DETAIL, opening ? LILAC : view.statusColor(), true);

        if (point == null) return;
        int blueStart = BAR_WIDTH + GAP + PADDING;
        String pointClock = opening ? tr("starts", seconds(view.number("opening", 0)))
                : clock(seconds(view.number("pointRemainingTicks", 0)));
        String direction = bearing(position, point);
        if (opening) {
            g.drawString(font, GuiTextHelper.ellipsize(font, pointClock, INFO_WIDTH), blueStart, FIRST_DETAIL, LILAC, true);
            g.drawString(font, GuiTextHelper.ellipsize(font, direction, INFO_WIDTH), blueStart, SECOND_DETAIL, MUTED, true);
        } else {
            g.drawString(font, pointClock, blueStart, FIRST_DETAIL, LILAC, true);
            int directionWidth = INFO_WIDTH - font.width(pointClock) - 6;
            String label = GuiTextHelper.ellipsize(font, direction, directionWidth);
            g.drawString(font, label, blueStart + INFO_WIDTH - font.width(label), FIRST_DETAIL, MUTED, true);
            if (view.next != null) {
                g.drawString(font, GuiTextHelper.ellipsize(font, tr("next", view.next.label()), INFO_WIDTH),
                        blueStart, SECOND_DETAIL, LILAC, true);
            }
        }
    }

    private static void score(GuiGraphics g, Font font, String team, int score, int goal, int x, boolean left, int accent) {
        g.drawManaged(() -> {
            for (int col = 0; col < BAR_WIDTH; col++) {
                float t = (left ? col : BAR_WIDTH - 1 - col) / (float) (BAR_WIDTH - 1);
                int alpha = Math.round(14 + 241 * t * t);
                g.fill(x + col, 0, x + col + 1, BAR_HEIGHT, alpha << 24 | accent);
                g.fill(x + col, BAR_HEIGHT - 1, x + col + 1, BAR_HEIGHT, alpha << 24 | 0xFFFFFF);
            }
        });
        g.fill(x, 22, x + BAR_WIDTH, BAR_HEIGHT - 1, 0xA518222B);
        int inner = left ? x + BAR_WIDTH - PADDING : x + PADDING;
        String value = Integer.toString(score);
        float size = 1.4f;
        float numberWidth = font.width(value) * size;
        String label = GuiTextHelper.ellipsize(font, team, INFO_WIDTH - Mth.ceil(numberWidth) - 6);
        g.drawString(font, label, left ? x + PADDING : x + BAR_WIDTH - PADDING - font.width(label), 7, INK, true);
        g.pose().pushPose();
        g.pose().translate(left ? inner - numberWidth : inner, 4, 0);
        g.pose().scale(size, size, 1);
        g.drawString(font, value, 0, 0, INK, true);
        g.pose().popPose();

        g.fill(x + PADDING, 19, x + BAR_WIDTH - PADDING, 21, 0xAF172029);
        int fill = Math.round(INFO_WIDTH * Mth.clamp(score / (float) goal, 0, 1));
        if (fill > 0) g.fill(left ? inner - fill : inner, 19, left ? inner : inner + fill, 21, 0xFF000000 | accent);
    }

    private static String bearing(Vec3 pos, Hill hill) {
        if (hill.bounds().contains(pos)) return tr("inside");
        Vec3 vector = hill.bounds().getCenter().subtract(pos);
        double angle = Math.atan2(vector.x, -vector.z);
        String cardinal = switch (Math.floorMod((int) Math.round(angle / (Math.PI / 2)), 4)) {
            case 1 -> "east";
            case 2 -> "south";
            case 3 -> "west";
            default -> "north";
        };
        return tr("bearing", tr(cardinal), Math.round(vector.length()));
    }

    private static int seconds(int ticks) { return Mth.ceil(Math.max(0, ticks) / 20f); }
}
