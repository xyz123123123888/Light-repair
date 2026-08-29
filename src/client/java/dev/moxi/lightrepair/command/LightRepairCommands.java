package dev.moxi.lightrepair.command;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.moxi.lightrepair.light.AutoLightRebuildManager;
import dev.moxi.lightrepair.light.LightRebuildManager;
import dev.moxi.lightrepair.light.LightSourceCache;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Light-repair（Max 特别版）的客户端指令注册。
 *
 * <p>提供三组指令：</p>
 * <ul>
 *   <li>{@code /lig reb} —— 手动触发一次「全量光照重建」（带 BossBar 进度，原指令驱动模式）；</li>
 *   <li>{@code /lig auto on|off} —— 开关「自动重建模式」：进 BE 服自动、多线程异步、静默无 BossBar。
 *       省略参数则为开关切换（读当前状态取反）；</li>
 *   <li>{@code /lig status} —— 查看当前自动模式状态、BE 连接状态与缓存概况。</li>
 * </ul>
 * 自动模式默认开启，适合「懒人」直接进服即用。
 */
public final class LightRepairCommands {

    private LightRepairCommands() {
    }

    /**
     * 注册指令 {@code /lig reb}、{@code /lig auto}、{@code /lig status}。
     */
    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            final LiteralArgumentBuilder<FabricClientCommandSource> lig = ClientCommands.literal("lig")

                    // /lig reb —— 手动一次性全量重建（带 BossBar）
                    .then(ClientCommands.literal("reb")
                            .executes(context -> {
                                LightRebuildManager.start();
                                return 1;
                            }))

                    // /lig auto [on|off] —— 开关自动模式
                    .then(ClientCommands.literal("auto")
                            .executes(context -> {
                                AutoLightRebuildManager.setAutoEnabled(!AutoLightRebuildManager.isAutoEnabled());
                                final boolean state = AutoLightRebuildManager.isAutoEnabled();
                                clientMessage(ChatFormatting.GREEN + "自动重建 " + (state ? "已开启（进 BE 服自动生效）" : "已关闭")
                                        + "，当前" + (AutoLightRebuildManager.isActive() ? "工作中" : "空闲"));
                                return 1;
                            })
                            .then(ClientCommands.argument("enabled", BoolArgumentType.bool())
                                    .executes(context -> {
                                        final boolean enabled = BoolArgumentType.getBool(context, "enabled");
                                        AutoLightRebuildManager.setAutoEnabled(enabled);
                                        clientMessage(ChatFormatting.GREEN + "自动重建 " + (enabled ? "已开启" : "已关闭"));
                                        return 1;
                                    })))

                    // /lig status —— 查看状态
                    .then(ClientCommands.literal("status")
                            .executes(context -> {
                                clientMessage(ChatFormatting.AQUA + "—— Light-repair Max 状态 ——");
                                clientMessage("自动模式："
                                        + (AutoLightRebuildManager.isAutoEnabled() ? "开启" : "关闭")
                                        + "，当前" + (AutoLightRebuildManager.isActive() ? "工作中" : "空闲"));
                                clientMessage("已缓存区块：" + LightSourceCache.chunkCount()
                                        + "，缓存光源方块：" + LightSourceCache.totalSourceCount());
                                return 1;
                            }));

            dispatcher.register(lig);
        });
    }

    private static void clientMessage(final String text) {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return;
        }
        minecraft.player.sendSystemMessage(Component.literal("[Light-repair] " + text));
    }
}