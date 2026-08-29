package dev.moxi.lightrepair.light;

import dev.moxi.lightrepair.detection.BedrockConnectionDetector;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * <b>自动光照重建管理器（Max 特别版核心）</b>。
 *
 * <p><b>定位与区别</b>：{@link LightRebuildManager} 是「指令驱动」（{@code /lig reb}）的一次性重建，
 * 会有 BossBar 进度条；本类则是<b>懒人版</b>——进入基岩版（BE）服务器后<b>自动</b>开始，
 * 全程<b>静默（不显示 BossBar）</b>，并以<b>多线程异步</b>方式持续工作：</p>
 *
 * <ul>
 *   <li><b>发现（扫描）在后台线程</b>：亮度扫描只读已加载区块的方块状态（无副作用），交给一个
 *       固定线程池并行处理，避免阻塞渲染线程；</li>
 *   <li><b>注入在主线程</b>：{@code checkBlock} 会改动光照引擎内部状态（非线程安全），必须回到主线程
 *       逐坐标执行，能量化控制每 tick 的注入量防止卡顿；</li>
 *   <li><b>缓存辅助</b>：扫描结果写入 {@link LightSourceCache} 持久化。区块（重新）加载时
 *       用 {@link LightEngineFixer#forceReinjectFromCache} 直接强制覆盖已缓存光源，无需重新扫描；</li>
 *   <li><b>生命周期</b>：由 {@link #tick()} 驱动。进入 BE 连接自动启动，离开自动停止并落盘缓存。</li>
 * </ul>
 *
 * <p><b>线程模型</b>：后台用单个 {@link ThreadPoolExecutor}（核心/最大线程数由配置决定，默认 {@value #WORKER_THREADS}），
 * 每个区块一个扫描任务；结果通过「待注入队列」交给主线程。进入无光源区块时以占位空集合写入缓存，
 * 避免反复压入队列。</p>
 *
 * <p><b>静默</b>：本类在任何时候都不渲染 HUD / BossBar（与 {@link LightRebuildManager} 相对），
 * 适合长时间后台运行，把界面让给玩家。</p>
 *
 * @see LightSourceCache
 * @see LightEngineFixer
 */
public final class AutoLightRebuildManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("light-repair/AutoLightRebuildManager");

    /** 后台扫描线程数（CPU 密集只读扫描；考虑主线程后续吞吐，默认 2）。 */
    private static final int WORKER_THREADS = 2;
    /** 后台线程空闲回收时间。 */
    private static final long KEEP_ALIVE_SECONDS = 20;
    /** 主线程每 tick 最多注入的坐标数（控制幅度，防止单帧卡死）。 */
    private static final int MAX_INJECT_PER_TICK = 64;
    /** 主线程每次扫描收集的最多区块批大小（决定每 tick 压多少个扫描任务）。 */
    private static final int SCAN_BATCH_PER_TICK = 4;
    /** 缓存自动落盘的 tick 间隔。 */
    private static final int SAVE_INTERVAL_TICKS = 200;

    /** 自动模式是否启用（false 时即使进 BE 服也不自动重建，保留给用户关闭）。 */
    private static volatile boolean autoEnabled = true;

    /** 后台扫描线程池（首次启动实例化）。 */
    private static ThreadPoolExecutor executor;
    /** 最近一次进入 BE 服后是否已启动。 */
    private static boolean active = false;

    /** 待主线程注入的「区块 → 光源坐标」批任务队列。 */
    private static final LinkedBlockingQueue<ScanResult> PENDING_INJECTIONS = new LinkedBlockingQueue<>();
    /** 已提交到线程池但尚未完成的区块扫描 Future。 */
    private static final LinkedBlockingQueue<Future<?>> PENDING_SCANS = new LinkedBlockingQueue<>();
    /** 累积的待写入缓存坐标数量（主线程注入时同步写缓存）。 */
    private static int injectedBlockCount = 0;
    /** 距上次落盘经过的 tick 数。 */
    private static int ticksSinceSave = 0;

    private AutoLightRebuildManager() {
    }

    /**
     * 启用/关闭自动模式（用于 {@code /lig auto} 开关）。默认开启。
     *
     * @param enabled true = 进 BE 服自动重建；false = 完全禁用自动重建
     */
    public static void setAutoEnabled(final boolean enabled) {
        autoEnabled = enabled;
        if (!enabled) {
            stop();
        }
    }

    /**
     * 自动模式是否启用（与「当前是否工作」区分：启用但尚未进 BE 服时，{@link #isActive()} 为 false）。
     *
     * @return true = 自动模式已开启
     */
    public static boolean isAutoEnabled() {
        return autoEnabled;
    }

    /**
     * 当前是否处于自动重建工作状态。
     *
     * @return true = 正在后台扫描/注入
     */
    public static boolean isActive() {
        return active;
    }

    /**
     * 每个客户端 tick 调用（由 LightRepairMod 注册，主线程）。
     *
     * <ul>
     *   <li>检测 BE 状态：进入则启动，离开则停止并落盘；</li>
     *   <li>消费线程池扫描结果，每 tick 注入不超过 {@value #MAX_INJECT_PER_TICK} 个坐标；</li>
     *   <li>持续向线程池派发待处理区块的扫描任务（每 tick 有限个）；</li>
     *   <li>周期性落盘缓存。</li>
     * </ul>
     */
    public static void tick() {
        if (!autoEnabled) {
            return;
        }

        final boolean bedrock = BedrockConnectionDetector.isBedrockActive();
        if (bedrock && !active) {
            start();
            return;
        }
        if (!bedrock && active) {
            stop();
            return;
        }

        if (!active) {
            return;
        }

        // 1) 消费扫描结果注入
        int injectedThisTick = 0;
        while (injectedThisTick < MAX_INJECT_PER_TICK) {
            final ScanResult result = PENDING_INJECTIONS.poll();
            if (result == null) {
                break;
            }
            if (result.sources != null && !result.sources.isEmpty()) {
                for (BlockPos pos : result.sources) {
                    if (injectedThisTick >= MAX_INJECT_PER_TICK) {
                        // 塞回队列头部，下个 tick 继续
                        PENDING_INJECTIONS.add(result);
                        break;
                    }
                    LightEngineFixer.injectBlock(pos);
                    injectedThisTick++;
                }
                if (injectedThisTick >= MAX_INJECT_PER_TICK && result.sources.size() > injectedThisTick) {
                    continue;
                }
            }
            // 写回缓存（即使空光源也表示该区块已扫描，避免重复扫）
            LightSourceCache.put(result.chunkPos, result.sources == null ? Set.of() : result.sources);
            injectedBlockCount += result.sources == null ? 0 : result.sources.size();
        }

        // 2) 回收完成的扫描 Future，并派发新的扫描任务
        dispatchScans();

        // 3) 周期性落盘
        ticksSinceSave++;
        if (ticksSinceSave >= SAVE_INTERVAL_TICKS) {
            ticksSinceSave = 0;
            LightSourceCache.save();
        }
    }

    /**
     * 回收已完成扫描任务并派发新任务，最多派发 {@value #SCAN_BATCH_PER_TICK} 个。
     */
    private static void dispatchScans() {
        // 清除已完成/取消的 Future
        PENDING_SCANS.removeIf(future -> {
            if (future.isDone()) {
                try {
                    future.get();
                } catch (InterruptedException | ExecutionException | CancellationException e) {
                    // 单个扫描失败不影响整体
                }
                return true;
            }
            return false;
        });

        final ClientLevel level = currentLevel();
        if (level == null) {
            return;
        }
        final List<ChunkPos> toScan = collectUncachedLoadedChunks(level);
        int dispatched = 0;
        for (ChunkPos chunkPos : toScan) {
            if (dispatched >= SCAN_BATCH_PER_TICK) {
                break;
            }
            // 已缓存区块直接走强制覆盖注入，不再重新扫描
            if (LightSourceCache.has(chunkPos)) {
                int n = LightEngineFixer.forceReinjectFromCache(chunkPos);
                if (n > 0) {
                    injectedBlockCount += n;
                }
                continue;
            }
            if (isAlreadyScheduled(chunkPos)) {
                continue;
            }
            final ChunkPos target = chunkPos;
            try {
                PENDING_SCANS.add(executor.submit(() -> scanChunk(target)));
                dispatched++;
            } catch (Throwable t) {
                LOGGER.warn("[Light-repair] 派发区块扫描任务失败：{}", t.toString());
            }
        }
    }

    /** 是否已有该区块的扫描任务在途。 */
    private static boolean isAlreadyScheduled(final ChunkPos chunkPos) {
        for (Future<?> f : PENDING_SCANS) {
            // 任务对象访问成本高，退化为「按待注入队列/进行中状态」近似：这里简单用缓存兜底。
            // 为避免重复扫描，只检查待注入队列中是否已排上该像素。
            for (ScanResult r : PENDING_INJECTIONS) {
                if (r.chunkPos.equals(chunkPos)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 进入 BE 服时启动自动模式：绑定服务器缓存、初始化线程池、清空历史队列。
     */
    private static void start() {
        active = true;
        injectedBlockCount = 0;
        ticksSinceSave = 0;
        PENDING_INJECTIONS.clear();
        PENDING_SCANS.clear();

        if (executor == null || executor.isShutdown()) {
            executor = new ThreadPoolExecutor(
                    WORKER_THREADS, WORKER_THREADS,
                    KEEP_ALIVE_SECONDS, TimeUnit.SECONDS,
                    new LinkedBlockingQueue<>(),
                    runnable -> {
                        final Thread thread = new Thread(runnable, "light-repair-auto-scan");
                        thread.setDaemon(true);
                        return thread;
                    });
        }

        // 绑定当前服务器缓存（地址优先取 currentServer，取不到则当前连接地址）。
        final String server = currentServerAddress();
        LightSourceCache.bindToServer(server);

        if (LightSourceCache.chunkCount() > 0) {
            // 有历史缓存：不需要在启动时全量扫描，交给区块加载事件强制覆盖；此处只派发未缓存区块。
            LOGGER.info("[Light-repair] 自动重建启动，已有 {} 个区块的光源缓存可供复用。", LightSourceCache.chunkCount());
        } else {
            LOGGER.info("[Light-repair] 自动重建启动（无历史缓存，开始后台扫描）。");
        }
    }

    /** 离开 BE 服时停止自动模式并落盘缓存。 */
    private static void stop() {
        active = false;
        LightSourceCache.save();
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        LOGGER.info("[Light-repair] 自动重建停止，本次共注入 {} 个光源方块。", injectedBlockCount);
    }

    /** 收集视野中「已加载且尚未缓存/未在扫描」的区块坐标。 */
    private static List<ChunkPos> collectUncachedLoadedChunks(final ClientLevel level) {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return List.of();
        }
        final int renderDistance = minecraft.options.getEffectiveRenderDistance();
        final int centerX = SectionPos.blockToSectionCoord(minecraft.player.getBlockX());
        final int centerZ = SectionPos.blockToSectionCoord(minecraft.player.getBlockZ());

        final List<ChunkPos> out = new ArrayList<>();
        for (int dx = -renderDistance; dx <= renderDistance; dx++) {
            for (int dz = -renderDistance; dz <= renderDistance; dz++) {
                final int cx = centerX + dx;
                final int cz = centerZ + dz;
                final ChunkPos pos = new ChunkPos(cx, cz);
                if (level.hasChunk(cx, cz) && !LightSourceCache.has(pos) && !isAlreadyScheduled(pos)) {
                    out.add(pos);
                }
            }
        }
        return out;
    }

    /**
     * 后台线程扫描单个区块的发光方块（只读，无副作用）。
     *
     * @param chunkPos 目标区块
     */
    private static void scanChunk(final ChunkPos chunkPos) {
        final ClientLevel level = currentLevel();
        if (level == null) {
            return;
        }
        final Set<BlockPos> sources = new HashSet<>();
        final LevelChunk chunk = level.getChunk(chunkPos.x(), chunkPos.z());
        if (chunk != null) {
            final int minX = chunkPos.getMinBlockX();
            final int minZ = chunkPos.getMinBlockZ();
            final LevelChunkSection[] sections = chunk.getSections();
            for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
                final LevelChunkSection section = sections[sectionIndex];
                if (section.hasOnlyAir()) {
                    continue;
                }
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
        }
        PENDING_INJECTIONS.offer(new ScanResult(chunkPos, sources));
    }

    /** 当前 BE 服务器地址（尽力而为，取不到返回 null 使缓存仅内存）。 */
    private static String currentServerAddress() {
        try {
            if (Minecraft.getInstance().getCurrentServer() != null) {
                final String ip = Minecraft.getInstance().getCurrentServer().ip;
                return ip == null ? null : ip.trim();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static ClientLevel currentLevel() {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null) {
            return null;
        }
        return minecraft.level;
    }

    /** 一个区块的扫描结果（交由主线程注入）。 */
    private static final class ScanResult {
        final ChunkPos chunkPos;
        final Set<BlockPos> sources;

        ScanResult(final ChunkPos chunkPos, final Set<BlockPos> sources) {
            this.chunkPos = chunkPos;
            this.sources = sources;
        }
    }
}