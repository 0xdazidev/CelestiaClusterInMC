package dev.celestianail.item;

import dev.celestianail.sunmoon.SunMoonServer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;

import javax.annotation.Nullable;
import java.util.List;

/**
 * 《日月前事》：渊下宫的石板书（原神里这本书是刻在石板上的）。右键打开阅读界面（client/SlateScreen），合上时按读了多少，有小概率招来天钉（sunmoon/SunMoonServer）。
 * 只在战利品箱里随机出现（sunmoon/SunMoonLoot），没有合成配方。还没有别的用处。
 */
public class SunMoonSlateItem extends Item {
    public SunMoonSlateItem(Properties props) {
        super(props);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (level.isClientSide) {
            DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> dev.celestianail.client.SlateScreen::open);
        } else if (player instanceof ServerPlayer sp) {
            SunMoonServer.onOpened(sp);
            level.playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.DEEPSLATE_TILES_HIT, SoundSource.PLAYERS, 0.6f, 0.8f);
        }
        player.awardStat(Stats.ITEM_USED.get(this));
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.celestianail.before_sun_and_moon.desc").withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
    }
}
