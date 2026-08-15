package dev.moxi.lightrepair.light;

import dev.moxi.lightrepair.detection.BedrockConnectionDetector;
import net.minecraft.ChatFormatting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Set;

/**
 * 「指令驱动」的全量光照重建管理器。
 *
 * <p><b>用途</b>：由玩家执行 {@code /lig reb} 触发一次性的光源重建，替代原先的后台实时补光
 * （后台周期扫描开销大，不适合光影/优化模组场景）。重建过程中在屏幕顶部显示一个
 * <b>BossBar 进度条</b>，并在聊天栏提示玩家把渲染距离拉满以获得更大重建范围。</p>
 *
 * <p><b>执行模型</b>：重建是重量级操作，为避免单帧卡死，采用<b>分 tick 执行</b>——每个客户端
 * tick 只处理 {@link #CHUNKS_PER_TICK} 个区块，同时更新进度条。区块内的发光方块坐标由
 * {@link LightEngineFixer#scanAndCache} 扫描并<b>临时缓存</b>，注入用
 * {@link LightEngineFixer#injectBlock} 逐坐标触发。</p>
 */
public final class LightRebuildManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("light-repair/LightRebuildManager");

    /** 每个客户端 tick 处理的区块数（控制单帧开销，避免卡顿）。 */
    private static final int CHUNKS_PER_TICK = 8;

    /** BossBar 进度条半宽（与 vanilla 一致）。 */
    private static final int BAR_HALF_WIDTH = 91;
    /** BossBar 进度条纵向位置。 */
    private static final int BAR_Y = 12;

    private static boolean running = false;
    private static List<ChunkPos> queue = List.of();
    private static int index = 0;
    private static int injectedThisRun = 0;

    private LightRebuildManager() {
    }

    /**
     * 触发一次全量光照重建（由 {@code /lig reb} 调用）。
     *
     * <p>仅当处于基岩版连接时生效；否则在聊天栏提示无需重建。启动时提示玩家拉满渲染距离，
     * 并收集当前渲染范围内已加载区块作为重建队列，随后由后续 tick 分块执行。</p>
     */
    public static void start() {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null || minecraft.player == null) {
            return;
        }
        if (!BedrockConnectionDetector.isBedrockActive()) {
            sendMessage(ChatFormatting.YELLOW + "当前不是基岩版连接，无需重建光照。");
            return;
        }

        running = true;
        index = 0;
        injectedThisRun = 0;
        queue = LightEngineFixer.collectLoadedChunksInView();

        sendMessage(ChatFormatting.GOLD + "开始重建区块光照，共 " + queue.size() + " 个区块。");
        sendMessage(ChatFormatting.GRAY + "提示：请把「渲染距离」拉到最大，可获得更大的重建范围。");
        LOGGER.info("[Light-repair] 开始全量光照重建，区块数：{}", queue.size());
    }

    /**
     * 每个客户端 tick 调用：若重建进行中，则继续处理下一批区块。
     *
     * <p>每 tick 最多处理 {@link #CHUNKS_PER_TICK} 个区块。全部处理完成后复位状态，并在
     * 聊天栏反馈本次注入的光源总数。</p>
     */
    public static void tick() {
        if (!running) {
            return;
        }
        int processed = 0;
        while (index < queue.size() && processed < CHUNKS_PER_TICK) {
            final ChunkPos chunkPos = queue.get(index++);
            final Set<net.minecraft.core.BlockPos> sources = LightEngineFixer.scanAndCache(chunkPos);
            for (net.minecraft.core.BlockPos pos : sources) {
                LightEngineFixer.injectBlock(pos);
            }
            injectedThisRun += sources.size();
            processed++;
        }
        if (index >= queue.size()) {
            running = false;
            sendMessage(ChatFormatting.GREEN + "光照重建完成，共注入 " + injectedThisRun + " 个光源方块。");
            LOGGER.info("[Light-repair] 全量光照重建完成，注入光源方块数：{}", injectedThisRun);
        }
    }

    /**
     * 当前是否正在重建。
     *
     * @return true 表示重建进行中，HUD 应显示进度条
     */
    public static boolean isRunning() {
        return running;
    }

    /**
     * 重建进度（0.0 ~ 1.0）。
     *
     * @return 已完成区块数 / 总区块数
     */
    public static float getProgress() {
        if (queue.isEmpty()) {
            return 1.0f;
        }
        return Math.min(1.0f, (float) index / queue.size());
    }

    /**
     * 渲染 BossBar 进度条（由 {@code HudElement} 在提取渲染状态时调用）。
     *
     * <p>仅在重建进行中绘制：屏幕顶部居中的深色背景条 + 紫色进度填充 + 百分比文字。</p>
     *
     * @param gui          当前 {@link GuiGraphicsExtractor}
     * @param deltaTracker 渲染插值（未使用）
     */
    public static void extractRenderState(final GuiGraphicsExtractor gui, final DeltaTracker deltaTracker) {
        if (!running) {
            return;
        }
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.font == null) {
            return;
        }
        final int centerX = gui.guiWidth() / 2;
        final float progress = getProgress();
        final int barLeft = centerX - BAR_HALF_WIDTH;

        // 深色背景条
        gui.fill(barLeft, BAR_Y, centerX + BAR_HALF_WIDTH, BAR_Y + 5, 0xFF000000);
        // 紫色进度填充（左对齐）。
        final int filledWidth = Math.round(BAR_HALF_WIDTH * 2 * progress);
        if (filledWidth > 0) {
            gui.fill(barLeft, BAR_Y, barLeft + filledWidth, BAR_Y + 5, 0xFFB000FF);
        }
        // 百分比文字
        final String text = "光照重建 " + Math.round(progress * 100) + "%";
        gui.centeredText(minecraft.font, text, centerX, BAR_Y + 7, 0xFFFFFFFF);
    }

    private static void sendMessage(final String messageText) {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return;
        }
        minecraft.player.sendSystemMessage(Component.literal("[Light-repair] " + messageText));
    }
}