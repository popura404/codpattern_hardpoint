package com.cdp.codpattern.hardpoint.client;

import com.cdp.codpattern.app.tdm.model.TdmTeamNames;
import com.cdp.codpattern.app.tdm.service.TdmSettlementTiming;
import com.cdp.codpattern.client.ClientMatchState;
import com.cdp.codpattern.client.gui.overlay.TdmSettlementRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Mth;

import java.util.List;
import java.util.Map;

import static com.cdp.codpattern.hardpoint.client.HardpointView.tr;

final class HardpointResult {
    private static final double STANDINGS_START = (TdmSettlementTiming.BACKDROP_TICKS
            + TdmSettlementTiming.RESULT_TICKS) / 20.0;

    private HardpointResult() {}

    static void render(GuiGraphics gui, Minecraft mc, HardpointView view, int width, int height, float partialTick) {
        int duration = Math.max(1, view.number("resultTicks", TdmSettlementTiming.TOTAL_TICKS));
        double ticks = duration - view.state.remainingTimeTicks()
                + Math.max(0, mc.level.getGameTime() - view.received) + partialTick;
        double seconds = Mth.clamp(ticks / duration, 0, 1) * TdmSettlementTiming.TOTAL_TICKS / 20.0;
        String winner = view.value("winner", "draw");
        String nativeTeam = switch (view.value("team", "")) {
            case "red" -> TdmTeamNames.KORTAC;
            case "blue" -> TdmTeamNames.SPECGRU;
            default -> "";
        };
        int redScore = view.number("redScore", 0);
        int blueScore = view.number("blueScore", 0);
        // Match rules can award victory despite the scores. Use the declared result for the intro.
        if (seconds < STANDINGS_START) {
            redScore = "red".equals(winner) ? 1 : 0;
            blueScore = "blue".equals(winner) ? 1 : 0;
        }

        var teams = ClientMatchState.teamPlayersSnapshot();
        var roster = Map.of(TdmTeamNames.KORTAC, teams.getOrDefault("red", List.of()),
                TdmTeamNames.SPECGRU, teams.getOrDefault("blue", List.of()));
        TdmSettlementRenderer.render(gui, mc.font, width, height, seconds, redScore, blueScore,
                nativeTeam, mc.player.getUUID(), roster, I18n.get("mode.codpattern_hardpoint.name"));
        String reason = switch (view.value("endReason", "")) {
            case "forfeit" -> tr("result_forfeit");
            case "manual" -> tr("result_manual");
            default -> "";
        };
        if (!reason.isEmpty() && seconds >= STANDINGS_START) {
            String footer = "draw".equals(winner) ? reason : tr("team_wins", HardpointView.teamName(winner)) + " · " + reason;
            gui.drawCenteredString(mc.font, footer, width / 2, height - mc.font.lineHeight - 8, 0xffd5dfdd);
        }
    }
}
