package dev.moxi.lightrepair.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.moxi.lightrepair.light.LightRebuildManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;

/**
 * Light-repair 的客户端指令注册。
 *
 * <p>当前提供：{@code /lig reb} —— 触发一次全量光照重建（见 {@link LightRebuildManager}）。
 * 该指令面向基岩版（ViaBedrock）连接下光源被限制的场景，重建过程会显示 BossBar 进度条。</p>
 */
public final class LightRepairCommands {

    private LightRepairCommands() {
    }

    /**
     * 注册指令 {@code /lig reb}。
     */
    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            final LiteralArgumentBuilder<FabricClientCommandSource> lig = ClientCommands.literal("lig")
                    .then(ClientCommands.literal("reb")
                            .executes(context -> {
                                LightRebuildManager.start();
                                return 1;
                            }));
            dispatcher.register(lig);
        });
    }
}