package dev.celestianail.item;

import dev.celestianail.entity.CelestiaNailEntity;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * 地原胚质（7.1 过场动画「遗赠」里若娜瓦用来摧毁天钉的那团光球）：对升空悬浮的天钉使用，触发天钉异象（十字光柱）。
 * 悬浮的天钉在地面以上 72 格，够不着，所以除了贴近右键天钉，也可以远远地用准心对准天钉使用（256 格内）。
 * 创造模式不消耗。
 */
public class EitrItem extends Item {
    public static final double RANGE = 256.0;

    public EitrItem(Properties props) {
        super(props);
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return true;
    }

    @Override
    public void appendHoverText(ItemStack stack, Level level, List<Component> lines, TooltipFlag flag) {
        lines.add(Component.translatable("item.celestianail.eitr.desc").withStyle(net.minecraft.ChatFormatting.LIGHT_PURPLE));
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        CelestiaNailEntity nail = aimedNail(level, player);
        if (nail == null || !nail.canTriggerAnomaly()) {
            if (!level.isClientSide) {
                String key = nail == null ? "message.celestianail.eitr_no_nail"
                        : nail.hasAnomaly() ? "message.celestianail.eitr_already" : "message.celestianail.eitr_not_hovering";
                player.displayClientMessage(Component.translatable(key), true);
            }
            return InteractionResultHolder.fail(stack);
        }
        if (!level.isClientSide) apply(nail, player, stack);
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    /** 服务器：触发异象，非创造模式消耗一个。光球出现在使用者右手前方。 */
    public static void apply(CelestiaNailEntity nail, Player player, ItemStack stack) {
        Vec3 look = player.getViewVector(1.0f);
        Vec3 right = look.cross(new Vec3(0, 1, 0));
        right = right.lengthSqr() < 1e-6 ? new Vec3(1, 0, 0) : right.normalize();
        Vec3 origin = player.getEyePosition().add(look.scale(1.6)).add(right.scale(0.45)).add(0, -0.3, 0);
        if (!nail.triggerAnomaly(origin)) return;
        if (!player.getAbilities().instabuild) stack.shrink(1);
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(), dev.celestianail.NailSounds.CALLER_LOCK.get(), SoundSource.PLAYERS, 1.0f, 1.3f);
        player.displayClientMessage(Component.translatable("message.celestianail.eitr_used"), true);
    }

    /** 准心对着的天钉：视线离天钉轴线（尖端到冠顶）足够近的里面最近的一根。 */
    static CelestiaNailEntity aimedNail(Level level, Player player) {
        Vec3 eye = player.getEyePosition(), look = player.getViewVector(1.0f);
        CelestiaNailEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (CelestiaNailEntity n : level.getEntitiesOfClass(CelestiaNailEntity.class, new AABB(eye, eye).inflate(RANGE))) {
            double tip = n.getY(), crown = tip + CelestiaNailEntity.NAIL_HEIGHT;
            // 视线上离天钉轴线最近的点（逐段取样足够准：轴线只有 36.5 格）
            double closest = Double.MAX_VALUE, along = 0;
            for (int k = 0; k <= 12; k++) {
                Vec3 p = new Vec3(n.getX(), tip + (crown - tip) * k / 12.0, n.getZ());
                Vec3 d = p.subtract(eye);
                double t = d.dot(look);
                if (t <= 0) continue;
                double miss = d.subtract(look.scale(t)).length();
                if (miss < closest) { closest = miss; along = t; }
            }
            if (along <= 0 || along > RANGE) continue;
            if (closest > Math.max(4.5 * dev.celestianail.NailScale.S, along * 0.03)) continue;     // 天钉半径附近或 1.7° 以内算对准
            if (along < bestDist) { bestDist = along; best = n; }
        }
        return best;
    }
}
