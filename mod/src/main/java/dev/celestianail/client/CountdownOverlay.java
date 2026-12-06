package dev.celestianail.client;

import dev.celestianail.strike.StrikeTimeline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

/** 屏幕上方的倒数：离玩家最近（4096 格内）的那次打击。 */
public final class CountdownOverlay {
    private CountdownOverlay() { }

    public static final IGuiOverlay OVERLAY = (gui, g, partialTick, width, height) -> {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui) return;
        ClientStrikes.Strike s = ClientStrikes.nearest(mc.player.position(), StrikeTimeline.BROADCAST_RANGE);
        if (s == null) return;
        double remain = StrikeTimeline.COUNTDOWN - s.seconds(partialTick);
        if (remain < 0) return;
        Font font = mc.font;
        double dx = s.target().x - mc.player.getX(), dz = s.target().z - mc.player.getZ();
        int dist = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
        // 最后 3 秒变红并闪烁
        boolean urgent = remain < 3.0;
        int color = urgent ? ((int) (remain * 6) % 2 == 0 ? 0xFF5050 : 0xFFD0D0) : 0xBFF0FF;

        g.pose().pushPose();
        g.pose().translate(width / 2f, 18f, 0f);
        g.pose().scale(1.3f, 1.3f, 1f);
        g.drawCenteredString(font, Component.translatable("hud.celestianail.countdown"), 0, 0, 0xE6F7FF);
        g.pose().popPose();

        g.pose().pushPose();
        g.pose().translate(width / 2f, 34f, 0f);
        g.pose().scale(3.2f, 3.2f, 1f);
        g.drawCenteredString(font, String.format("%.1f", remain), 0, 0, color);
        g.pose().popPose();

        g.pose().pushPose();
        g.pose().translate(width / 2f, 66f, 0f);
        g.drawCenteredString(font, Component.translatable("hud.celestianail.distance", dist), 0, 0, 0xA0C8E0);
        g.pose().popPose();
    };
}
