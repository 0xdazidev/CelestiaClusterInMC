package dev.celestianail.item;

import dev.celestianail.strike.StrikeManager;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** 天钉引导器：右键，用准心选中最远 512 格内的地面，召唤一次打击。 */
public class NailCallerItem extends Item {
    public static final double RANGE = 512.0;

    public NailCallerItem(Properties props) {
        super(props);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide) return InteractionResultHolder.success(stack);
        HitResult hit = player.pick(RANGE, 1.0f, true);
        if (hit.getType() == HitResult.Type.MISS) {
            player.displayClientMessage(Component.translatable("message.celestianail.no_target"), true);
            return InteractionResultHolder.fail(stack);
        }
        Vec3 p = hit.getLocation();
        int x = (int) Math.floor(p.x), z = (int) Math.floor(p.z);
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        StrikeManager.start((ServerLevel) level, new Vec3(x + 0.5, y, z + 0.5), player);
        player.getCooldowns().addCooldown(this, 40);
        if (dev.celestianail.NailConfig.strikeMode() != dev.celestianail.NailConfig.StrikeMode.STRIKE_73) {
            level.playSound(null, player.getX(), player.getY(), player.getZ(), dev.celestianail.NailSounds.CALLER_LOCK.get(), SoundSource.PLAYERS, 1.0f, 1.0f);
        }
        player.displayClientMessage(Component.translatable("message.celestianail.target_locked", x, y, z), true);
        return InteractionResultHolder.consume(stack);
    }
}
