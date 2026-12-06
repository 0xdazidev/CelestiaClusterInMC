package dev.celestianail.attention;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 天理注视值（主世界一份，存进世界存档）：每个格子（4×4 区块 = 64×64 格）一份注视值（0..1，满了天钉降临）、
 * 是否已经提示过、零件是谁放的；外加正在降临的那一次（星芒越闪越亮的 60 秒里，重启也接着来）。
 */
public final class AttentionData extends SavedData {
    private static final String NAME = "celestianail_attention";

    public static final class Cell {
        public float attention;
        public boolean warned;
        /** 零件是谁放的（按权重），只留前 8 个。 */
        public final Map<UUID, Float> contributors = new HashMap<>();
        // 上一次评估的结果（不存档，每分钟重算）
        public transient double score, parts, activity, kills, throughput, coef;
        /** 平滑后的分数（半衰期 AttentionServer.SMOOTH_HALF_MIN）。 */
        public transient double smooth;
        public transient double cx, cy, cz, yLo, yHi;
        public transient int[] counts = new int[MachineScanner.TYPES];
        public transient boolean evaluated;
        /** 崩服机器的分数（≥ 1 = 认定是崩服 / 卡服机器）、主要原因（AttentionServer.LAG_*）、原因里的数字、崩服信号的重心。 */
        public transient double lag;
        public transient int lagReason = -1;
        public transient double lagAmount;
        public transient int lagKind = -1;
        public transient double lcx, lcy, lcz;
    }

    /** 正在降临：星芒越闪越亮，fireAt 时打下去。 */
    /** lag = 招来它的是崩服 / 卡服机器（严打：只用动能打击、坑更大，打完清掉周围堆积的实体）。 */
    public record Descent(long cell, double x, double y, double z, double yLo, double yHi, long start, long fireAt, boolean lag) { }

    final Map<Long, Cell> cells = new LinkedHashMap<>();
    Descent descent;

    public static AttentionData get(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(AttentionData::load, AttentionData::new, NAME);
    }

    Cell cell(long key) {
        return cells.computeIfAbsent(key, k -> new Cell());
    }

    private static AttentionData load(CompoundTag tag) {
        AttentionData d = new AttentionData();
        for (Tag t : tag.getList("Cells", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag) t;
            Cell cell = new Cell();
            cell.attention = c.getFloat("Attention");
            cell.warned = c.getBoolean("Warned");
            for (Tag u : c.getList("Contributors", Tag.TAG_COMPOUND)) {
                CompoundTag ct = (CompoundTag) u;
                cell.contributors.put(ct.getUUID("Id"), ct.getFloat("W"));
            }
            d.cells.put(c.getLong("Key"), cell);
        }
        if (tag.contains("Descent")) {
            CompoundTag c = tag.getCompound("Descent");
            d.descent = new Descent(c.getLong("Cell"), c.getDouble("X"), c.getDouble("Y"), c.getDouble("Z"), c.getDouble("YLo"), c.getDouble("YHi"),
                    c.getLong("Start"), c.getLong("FireAt"), c.getBoolean("Lag"));
        }
        return d;
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag list = new ListTag();
        for (Map.Entry<Long, Cell> e : cells.entrySet()) {
            Cell cell = e.getValue();
            if (cell.attention < 1e-4f && cell.contributors.isEmpty()) continue;
            CompoundTag c = new CompoundTag();
            c.putLong("Key", e.getKey());
            c.putFloat("Attention", cell.attention);
            c.putBoolean("Warned", cell.warned);
            ListTag cl = new ListTag();
            for (Map.Entry<UUID, Float> u : cell.contributors.entrySet()) {
                CompoundTag ct = new CompoundTag();
                ct.putUUID("Id", u.getKey());
                ct.putFloat("W", u.getValue());
                cl.add(ct);
            }
            c.put("Contributors", cl);
            list.add(c);
        }
        tag.put("Cells", list);
        if (descent != null) {
            CompoundTag c = new CompoundTag();
            c.putLong("Cell", descent.cell()); c.putDouble("X", descent.x()); c.putDouble("Y", descent.y()); c.putDouble("Z", descent.z());
            c.putDouble("YLo", descent.yLo()); c.putDouble("YHi", descent.yHi()); c.putLong("Start", descent.start()); c.putLong("FireAt", descent.fireAt());
            if (descent.lag()) c.putBoolean("Lag", true);
            tag.put("Descent", c);
        }
        return tag;
    }
}
