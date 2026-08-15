package dev.moxi.lightrepair;

import dev.moxi.lightrepair.command.LightRepairCommands;
import dev.moxi.lightrepair.light.LightLevelManager;
import dev.moxi.lightrepair.light.LightRebuildManager;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Light-repair 客户端入口。
 *
 * <p>目标：修复 ViaFabricPlus 连接基岩版（Bedrock）服务器后光照被限制的问题。
 * 根因见 docs/01-RESEARCH.md：ViaBedrock 的 ChunkTracker 未翻译方块光照（block light）。</p>
 *
 * <p>当前实现：
 * <ol>
 *   <li>检测当前是否为 ViaBedrock 基岩版连接；</li>
 *   <li>通过指令 <code>/lig reb</code> 手动触发全量光照重建（见 {@link LightRebuildManager}），
 *       配合 {@link LayerLightSectionStorageMixin} 在 BE 下强制 BLOCK 光照层生效，真实还原
 *       发光方块的光照；</li>
 * </ol>
 * 光照重建采用指令驱动 + 坐标缓存，避免后台实时补光的性能开销（适合光影/优化模组场景）。</p>
 */
public final class LightRepairMod implements ClientModInitializer {

    public static final String MOD_ID = "light-repair";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitializeClient() {
        LOGGER.info("[Light-repair] 客户端模组已加载（指令驱动光照重建）。");

        // 每个客户端 tick 结束时调用：BE 连接状态检测 + 驱动指令触发的重建任务分块执行。
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            LightLevelManager.tick();
            LightRebuildManager.tick();
        });

        // 重建进行中时，在屏幕顶部绘制 BossBar 进度条（通过 HUD 渲染状态提取钩子）。
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "rebuild_progress"), LightRebuildManager::extractRenderState);

        // 注册指令：/lig reb 触发全量光照重建。
        LightRepairCommands.register();
    }
}
