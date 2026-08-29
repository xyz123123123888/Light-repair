package dev.moxi.lightrepair;

import dev.moxi.lightrepair.command.LightRepairCommands;
import dev.moxi.lightrepair.light.AutoLightRebuildManager;
import dev.moxi.lightrepair.light.LightEngineFixer;
import dev.moxi.lightrepair.light.LightLevelManager;
import dev.moxi.lightrepair.light.LightRebuildManager;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Light-repair 客户端入口（Max 特别版）。
 *
 * <p>沿用 Light-repair 的定位——修复 ViaFabricPlus 连接基岩版（Bedrock）服务器后光照被限制的问题
 * （根因见 docs/01-RESEARCH.md：ViaBedrock 的 ChunkTracker 未翻译方块光照 block light）。</p>
 *
 * <p>Max 版新增<b>自动模式</b>（默认启用）：
 * <ol>
 *   <li>进入 BE 服务器后 <b>自动</b>启动后台<b>多线程异步</b>光照重建，全程<b>静默</b>（无 BossBar），
 *       详见 {@link AutoLightRebuildManager}；</li>
 *   <li>光源坐标<b>持久化缓存</b>到磁盘（按服务器隔离），区块（重新）加载时通过
 *       {@link ClientChunkEvents#CHUNK_LOAD} 用 {@link LightEngineFixer#forceReinjectFromCache}
 *       <b>强制覆盖</b>已缓存光源，确保光源第一时间恢复；</li>
 *   <li>指令模式 <code>/lig reb</code> 仍保留，供手动一次性全量重建（带 BossBar 进度）。</li>
 * </ol></p>
 */
public final class LightRepairMod implements ClientModInitializer {

    public static final String MOD_ID = "light-repair";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitializeClient() {
        LOGGER.info("[Light-repair] 客户端模组已加载（Max 特别版：自动模式 + 多线程 + 持久化缓存）。");

        // 每个客户端 tick 结束时调用：BE 状态检测 + 指令重建 + 自动模式调度。
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            LightLevelManager.tick();
            LightRebuildManager.tick();
            AutoLightRebuildManager.tick();
        });

        // 区块加载时，若自动模式已有该区块的光源缓存，则强制覆盖注入（由主线程调用 checkBlock）。
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            if (AutoLightRebuildManager.isActive()) {
                LightEngineFixer.forceReinjectFromCache(chunk.getPos());
            }
        });

        // 指令触发的重建进行中时，在屏幕顶部绘制 BossBar 进度条（自动模式不显示，见 AutoLightRebuildManager）。
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "rebuild_progress"), LightRebuildManager::extractRenderState);

        // 注册指令：/lig reb 触发一次全量光照重建（手动模式）。
        LightRepairCommands.register();
    }
}
