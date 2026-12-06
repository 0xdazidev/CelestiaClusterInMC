package dev.celestianail.sanct;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * 圣土沙：圣土化到最后（白色荒漠）时，天钉周围的沙子和表层岩石变成的白色沙地（见 SanctifiedWorld / SanctifiedTerrain）。
 * 和沙子一样会掉落（只在有方块更新时；圣土化换方块时不触发更新，所以不会整片塌下去），落下的粉尘是白色的。
 */
public class SanctifiedSandBlock extends FallingBlock {
    public SanctifiedSandBlock(Properties properties) {
        super(properties);
    }

    @Override
    public int getDustColor(BlockState state, BlockGetter level, BlockPos pos) {
        return 0xECEFF4;
    }
}
