package dev.moxi.lightrepair.light;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 客户端自建光源（独立于 ViaBedrock 的光照转译）。
 *
 * <p><b>思路</b>：不依赖 ViaBedrock 是否转译了 block light——它转译的时机与精度都无法控制，
 * 导致「部分发光方块亮、部分不亮」。本类改为<b>由玩家手动触发（{@code /lig reb}）一次全量重建</b>：
 * 扫描渲染范围内已加载区块的「能发光的方块」，把坐标<b>映射缓存</b>下来，再对每个坐标<b>逐坐标
 * 注入 block light</b>。光由 MC 原生光照引擎按方块发光值（{@code getLightEmission}）计算并真实
 * 写入数据层，精度不受 Via 影响。</p>
 *
 * <p><b>为什么放弃实时补光</b>：后台每几 tick 全量扫描开销大，且会与光影/优化模组抢性能。
 * 改为指令驱动的一次性重建，并<b>临时缓存</b>发光方块坐标——下次再执行指令时优先复用缓存，
 * 只增量扫描新增/变化的区块，避免重复全量遍历。</p>
 *
 * <p><b>为什么天然兼容 Sodium / 光影 / 其他模组</b>：光被真实写入 block light 数据层
 * （配合 {@link LayerLightSectionStorageMixin} 的 guard），而 Sodium 等渲染器读取的就是这份
 * 数据，因此<b>无需硬依赖 Sodium 就能正确显示</b>，也不触碰方块状态，无 setBlock 副作用。</p>
 */
public final class LightEngineFixer {

    private static final Logger LOGGER = LoggerFactory.getLogger("light-repair/LightEngineFixer");

    /**
     * 发光方块坐标缓存（临时，仅内存）：{@code ChunkPos -> 该区块内「能发光的方块」坐标集合}。
     *
     * <p>指令首次执行时全量扫描建立；后续指令优先读取，避免重复扫描。区块数据变化后
     * （如玩家放置/破坏光源）缓存可能过期，故重建时总是重新扫描当前视野内核到的新区块，
     * 并对仍存在的发光方块做增量更新。</p>
     */
    private static final Map<ChunkPos, Set<BlockPos>> LIGHT_SOURCE_CACHE = new HashMap<>();

    private LightEngineFixer() {
    }

    /**
     * 收集玩家渲染范围内所有「已加载」区块坐标，供全量重建扫描。
     *
     * <p>只收集渲染距离内、且 {@code hasChunk} 为真的区块；渲染距离外/未加载的区块没有方块
     * 数据，无法重建（这也是指令触发时提醒玩家拉满渲染距离的原因）。</p>
     *
     * @return 已加载区块坐标列表（可能为空）
     */
    public static List<ChunkPos> collectLoadedChunksInView() {
        final ClientLevel level = currentLevel();
        if (level == null || currentPlayer() == null) {
            return List.of();
        }
        final int renderDistance = Minecraft.getInstance().options.getEffectiveRenderDistance();
        final int centerX = SectionPos.blockToSectionCoord(currentPlayer().getBlockX());
        final int centerZ = SectionPos.blockToSectionCoord(currentPlayer().getBlockZ());

        final List<ChunkPos> out = new ArrayList<>();
        for (int dx = -renderDistance; dx <= renderDistance; dx++) {
            for (int dz = -renderDistance; dz <= renderDistance; dz++) {
                final int cx = centerX + dx;
                final int cz = centerZ + dz;
                if (level.hasChunk(cx, cz)) {
                    out.add(new ChunkPos(cx, cz));
                }
            }
        }
        return out;
    }

    /**
     * 扫描单个区块内的「能发光的方块」，把坐标写入缓存并返回。
     *
     * <p>仅遍历区块内非全空气的 section，用 {@code getLightEmission() > 0} 判定发光方块。
     * 纯区块级遍历（不递归邻域），scan 阶段只关心「哪些方块发光」，跨区块传播交给注入阶段
     * 的光照引擎完成。</p>
     *
     * @param chunkPos 目标区块坐标
     * @return 该区块内发光方块的坐标集合（可能为空）
     */
    public static Set<BlockPos> scanAndCache(final ChunkPos chunkPos) {
        final ClientLevel level = currentLevel();
        if (level == null || chunkPos == null) {
            return Set.of();
        }
        final Set<BlockPos> sources = new HashSet<>();
        final LevelChunk chunk = level.getChunk(chunkPos.x(), chunkPos.z());
        if (chunk == null) {
            return sources;
        }
        final int minX = chunkPos.getMinBlockX();
        final int minZ = chunkPos.getMinBlockZ();
        final LevelChunkSection[] sections = chunk.getSections();
        for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
            final LevelChunkSection section = sections[sectionIndex];
            if (section.hasOnlyAir()) {
                continue;
            }
            // 该 section 覆盖的全局 Y 起点：区块最小 Y + 区块索引 * 16。
            final int minY = chunk.getMinY() + sectionIndex * 16;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        final BlockState state = section.getBlockState(x, y, z);
                        if (state.getLightEmission() > 0) {
                            sources.add(new BlockPos(minX + x, minY + y, minZ + z));
                        }
                    }
                }
            }
        }
        LIGHT_SOURCE_CACHE.put(chunkPos, sources);
        return sources;
    }

    /**
     * 对单个方块坐标注入/刷新 block light。
     *
     * <p>通过 {@code LightEngine.checkBlock} 让光照引擎重新评估该方块：因为 ViaBedrock 清空了
     * block light 数据层（存储光为 0），而方块发光值 > 0，差值非零会触发 {@code enqueueIncrease}
     * 传播，从而恢复真实光照。配合 {@link LayerLightSectionStorageMixin} 在 BE 下强制
     * {@code storingLightForSection}/{@code lightOnInSection} 为 true，发光值能被正确读取。</p>
     *
     * @param pos 发光方块坐标
     */
    public static void injectBlock(final BlockPos pos) {
        final ClientLevel level = currentLevel();
        if (level == null || pos == null) {
            return;
        }
        try {
            level.getLightEngine().checkBlock(pos);
        } catch (Throwable throwable) {
            // 单个光源注入失败不应导致崩溃，记录后继续。
            LOGGER.warn("[Light-repair] 方块 ({}, {}, {}) 光源注入失败：{}",
                    pos.getX(), pos.getY(), pos.getZ(), throwable.toString());
        }
    }

    /**
     * 缓存中记录的发光方块总数（用于重建完成后反馈）。
     *
     * @return 缓存内所有发光方块坐标总数
     */
    public static int getCachedSourceCount() {
        int count = 0;
        for (Set<BlockPos> sources : LIGHT_SOURCE_CACHE.values()) {
            count += sources.size();
        }
        return count;
    }

    /**
     * 清空发光方块坐标缓存（下次指令全量重建时重新扫描）。
     */
    public static void clearCache() {
        LIGHT_SOURCE_CACHE.clear();
    }

    /**
     * <b>从持久化缓存强制覆盖</b>（Max 特别版专用）。
     *
     * <p>当某个区块（重新）加载时，直接读取 {@link LightSourceCache} 中已保存的该区块光源坐标，
     * 对每个坐标调用 {@link #injectBlock} 强制注入。这样即使 ViaBedrock 清空了 block light，
     * 光源也能在区块加载后第一时间恢复，而无需等待完整重建扫描。</p>
     *
     * <p>必须由<b>主线程</b>调用（光照引擎非线程安全）。返回实际注入的坐标数供调用方统计。</p>
     *
     * @param chunkPos 目标区块坐标
     * @return 本次强制覆盖注入的光源坐标数
     */
    public static int forceReinjectFromCache(final ChunkPos chunkPos) {
        final Set<BlockPos> cached = LightSourceCache.get(chunkPos);
        if (cached.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (BlockPos pos : cached) {
            injectBlock(pos);
            count++;
        }
        return count;
    }

    private static ClientLevel currentLevel() {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null) {
            return null;
        }
        return minecraft.level;
    }

    private static net.minecraft.world.entity.player.Player currentPlayer() {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return null;
        }
        return minecraft.player;
    }
}