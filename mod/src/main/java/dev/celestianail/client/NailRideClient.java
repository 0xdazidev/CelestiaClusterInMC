package dev.celestianail.client;

import dev.celestianail.entity.CelestiaNailEntity;
import dev.celestianail.entity.NailPart;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * 站在天钉上的本地玩家跟着天钉动（升空、悬浮时上下浮动、缓降）。玩家的位置以客户端为准，所以由客户端挪；
 * 往上时直接把脚放到新的盒顶上：盒子顶进脚里的话，原版碰撞会忽略已经重叠的盒子，人就从天钉里掉下去了。
 */
public final class NailRideClient {
    private NailRideClient() { }

    public static void carry(NailPart[] parts, double dy) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p == null || p.isSpectator() || p.isPassenger() || p.getAbilities().flying) return;
        double top = CelestiaNailEntity.standingTop(p.getBoundingBox(), parts);
        if (Double.isNaN(top)) return;
        double y = dy > 0 ? Math.max(p.getY() + dy, top + dy) : p.getY() + dy;
        p.setPos(p.getX(), y, p.getZ());
        p.fallDistance = 0;
    }
}
