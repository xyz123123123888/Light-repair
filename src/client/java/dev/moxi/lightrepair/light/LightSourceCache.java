package dev.moxi.lightrepair.light;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * <b>光源状态持久化缓存</b>（Max 特别版核心）。
 *
 * <p>区别于 {@link LightEngineFixer} 里的内存临时缓存，本类将「已扫描发现的发光方块坐标」<b>持久化
 * 到磁盘</b>，并按<b>服务器地址隔离</b>（哈希目录），供以下两种场景使用：</p>
 *
 * <ul>
 *   <li><b>跨连接复用</b>：重进同一基岩版服务器时，无需重新全量扫描，直接读取上次算好的发光坐标，
 *       立刻用于「加载时强制覆盖」；</li>
 *   <li><b>加载时强制覆盖</b>：区块（重新）加载后，立即从缓存取出该区块的光源坐标并强制注入，
 *       保证 ViaBedrock 清空 block light 后光源能第一时间恢复，而不必等待完整重建。</li>
 * </ul>
 *
 * <p><b>线程安全</b>：内部使用粗粒度 {@code synchronized} 保护，兼顾后台线程池写入与主线程读取；
 * 每个区块的数据独立隔离在各自条目中，避免跨区块竞争。缓存为「尽力而为」——损坏或缺写时静默回退，
 * 不影响主功能。</p>
 *
 * <p><b>目录结构</b>：{@code config/light-repair/cache/<serverHash>.json}，其中 {@code <serverHash>}
 * 由服务器地址哈希得出，避免不同服务器间的光源坐标互相污染（同一份坐标在不同世界语义不同）。</p>
 *
 * @see LightEngineFixer
 */
public final class LightSourceCache {

    private static final Logger LOGGER = LoggerFactory.getLogger("light-repair/LightSourceCache");

    /** 缓存文件使用的 JSON 序列化器。 */
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** 磁盘缓存条目类型：{@code "x,z" -> ["x,y,z", ...]}。 */
    private static final Type CACHE_TYPE = new TypeToken<Map<String, Set<String>>>() {
    }.getType();

    /** 缓存根目录（config/light-repair/cache），由 {@link #init()} 惰性创建。 */
    private static Path cacheDir;
    /** 当前服务器对应的缓存文件路径（进入 BE 服后由 {@link #bindToServer(String)} 设置）。 */
    private static Path currentServerCacheFile;

    /** 内存态缓存：{@code ChunkPos -> 光源 BlockPos 集合}。 */
    private static final Map<ChunkPos, Set<BlockPos>> CACHE = new ConcurrentHashMap<>();

    private LightSourceCache() {
    }

    /**
     * 初始化缓存根目录（在进入 BE 服、准备写入前调用一次，幂等）。
     */
    public static void init() {
        if (cacheDir == null) {
            cacheDir = FabricLoader.getInstance().getConfigDir().resolve("light-repair").resolve("cache");
            try {
                Files.createDirectories(cacheDir);
            } catch (IOException e) {
                LOGGER.warn("[Light-repair] 创建光源缓存目录失败：{}", e.toString());
            }
        }
    }

    /**
     * 绑定当前服务器并加载其历史缓存。
     *
     * <p>传入服务器地址（形如 {@code host:port}），以地址哈希作为缓存文件名，从而隔离不同服务器。
     * 加载成功后，跨连接的光源坐标即可复用。</p>
     *
     * @param serverAddress 服务器地址；null/空则不再绑定缓存文件（仅内存）
     */
    public static synchronized void bindToServer(final String serverAddress) {
        init();
        CACHE.clear();
        currentServerCacheFile = null;

        if (serverAddress == null || serverAddress.isEmpty()) {
            return;
        }
        currentServerCacheFile = cacheDir.resolve(serverAddress.hashCode() + ".json");
        loadFromDisk(currentServerCacheFile);
        LOGGER.info("[Light-repair] 已绑定光源缓存服务器 {}（共 {} 个区块缓存）",
                serverAddress, CACHE.size());
    }

    /**
     * 记录某区块的发光方块坐标（并入缓存并同步提交为新近状态）。
     *
     * @param chunkPos 区块坐标
     * @param sources  该区块内发光方块坐标集合；为空表示该区块无光源，也会记录占位
     */
    public static synchronized void put(final ChunkPos chunkPos, final Set<BlockPos> sources) {
        if (chunkPos == null) {
            return;
        }
        final Set<BlockPos> copy = sources == null || sources.isEmpty()
                ? Set.of()
                : new HashSet<>(sources);
        CACHE.put(chunkPos, copy);
    }

    /**
     * 获取某区块缓存的光源坐标；无缓存返回空集合（不返回 null）。
     */
    public static Set<BlockPos> get(final ChunkPos chunkPos) {
        final Set<BlockPos> sources = CACHE.get(chunkPos);
        return sources == null ? Set.of() : sources;
    }

    /**
     * 是否已有某区块的光源缓存（避免重复扫描）。
     *
     * @return true = 该区块的光源坐标已缓存，可直接强制覆盖
     */
    public static boolean has(final ChunkPos chunkPos) {
        return CACHE.containsKey(chunkPos);
    }

    /**
     * 当前缓存覆盖的区块总数。
     */
    public static int chunkCount() {
        return CACHE.size();
    }

    /**
     * 缓存内所有发光方块坐标总数。
     */
    public static int totalSourceCount() {
        int count = 0;
        for (Set<BlockPos> sources : CACHE.values()) {
            count += sources.size();
        }
        return count;
    }

    /**
     * 将缓存写回磁盘（进入/离开服务器、周期性或重建完成时调用）。
     *
     * <p>将整个内存缓存<b>全量序列化</b>为一份 JSON 写盘。缓存规模可控（单文件）、且仅在连接
     * 建立/离开与周期性（约 10 秒）触发，全量写出成本可接受，逻辑也最简单、不易出错。
     * 未绑定服务器文件（纯内存）时直接返回。</p>
     */
    public static synchronized void save() {
        if (currentServerCacheFile == null) {
            return;
        }
        final Map<String, Set<String>> flat = new LinkedHashMap<>();
        for (Map.Entry<ChunkPos, Set<BlockPos>> entry : CACHE.entrySet()) {
            final ChunkPos chunkPos = entry.getKey();
            final Set<BlockPos> sources = entry.getValue();
            final String key = chunkPos.x() + "," + chunkPos.z();
            flat.put(key, sourcesToFlat(sources));
        }
        try {
            Files.writeString(currentServerCacheFile, GSON.toJson(flat, CACHE_TYPE), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("[Light-repair] 光源缓存写入失败：{}", e.toString());
        }
    }

    private static Set<String> sourcesToFlat(final Set<BlockPos> sources) {
        final Set<String> flat = new HashSet<>(sources.size());
        for (BlockPos pos : sources) {
            flat.add(pos.getX() + "," + pos.getY() + "," + pos.getZ());
        }
        return flat;
    }

    /**
     * 从磁盘加载缓存文件到内存。
     *
     * @param file 缓存文件路径（可能不存在）
     */
    private static void loadFromDisk(final Path file) {
        if (!Files.exists(file)) {
            return;
        }
        try {
            final String json = Files.readString(file, StandardCharsets.UTF_8);
            final Map<String, Set<String>> flat = GSON.fromJson(json, CACHE_TYPE);
            if (flat == null) {
                return;
            }
            for (Map.Entry<String, Set<String>> entry : flat.entrySet()) {
                final String[] xy = entry.getKey().split(",");
                if (xy.length != 2) {
                    continue;
                }
                int cx;
                int cz;
                try {
                    cx = Integer.parseInt(xy[0]);
                    cz = Integer.parseInt(xy[1]);
                } catch (NumberFormatException e) {
                    continue;
                }
                final Set<BlockPos> sources = new HashSet<>();
                if (entry.getValue() != null) {
                    for (String s : entry.getValue()) {
                        final String[] xyz = s.split(",");
                        if (xyz.length == 3) {
                            try {
                                sources.add(new BlockPos(Integer.parseInt(xyz[0]),
                                        Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2])));
                            } catch (NumberFormatException ignored) {
                                // 单个脏坐标跳过，不影响整体
                            }
                        }
                    }
                }
                CACHE.put(new ChunkPos(cx, cz), sources);
            }
        } catch (Throwable t) {
            LOGGER.warn("[Light-repair] 光源缓存加载失败（将重建）：{}", t.toString());
        }
    }
}