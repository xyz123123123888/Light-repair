package dev.moxi.lightrepair.light;

import dev.moxi.lightrepair.detection.BedrockConnectionDetector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 光照修复总控（BE 连接检测 + 状态归零）。
 *
 * <p>真实的光照修复（火把/萤石等发光方块的 block light 重算）由
 * {@link LayerLightSectionStorageMixin} 在光照引擎热路径上完成——在 BE 连接下对 BLOCK 光照层
 * 强制「存储光照」与「启用光照」，并配合 {@code getStoredLevel}/{@code setStoredLevel} 的数据层
 * 守卫，让发光方块能正常读取并传播发光值，夜晚保持真实光照（不再使用 gamma 全亮兜底）。
 * 本类只负责：刷新缓存的 BE 状态、在连接状态变化时清空已处理区块集合。</p>
 *
 * <p>说明：早期版本曾用「修改 gamma 全亮」兜底保证画面不黑，但那是治标手段且会破坏夜晚氛围，
 * 现已按用户要求移除，改用真实光照。</p>
 */
public final class LightLevelManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("light-repair/LightLevelManager");

    /** 上一次检测到的 BE 连接状态，用于只在状态变化时打日志。 */
    private static boolean lastBedrockState = false;

    private LightLevelManager() {
    }

    /**
     * 每个客户端 tick 调用一次（由 LightRepairMod 注册）。
     *
     * <p>职责：刷新缓存的 BE 状态（供光照引擎热路径读取），并在连接状态变化时做一次性的
     * 状态归零（清空已处理区块集合）。<b>不做 gamma 全亮</b>——真实光照修复（见
     * {@link LayerLightSectionStorageMixin}）已能还原火把/萤石等发光方块，夜晚应保持真实黑暗。</p>
     */
    public static void tick() {
        // 刷新缓存状态（廉价反射扫描，仅 tick 一次），供光照引擎热路径读取。
        BedrockConnectionDetector.refreshCachedState();
        final boolean bedrock = BedrockConnectionDetector.isBedrockActive();

        if (bedrock != lastBedrockState) {
            lastBedrockState = bedrock;
            LOGGER.info("[Light-repair] BE 连接状态变化：{}", bedrock);
            // 光照重建已改为指令驱动（/lig reb），此处不再自动补光。
        }
    }
}
