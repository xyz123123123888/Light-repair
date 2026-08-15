package dev.moxi.lightrepair.detection;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

/**
 * BE（基岩版）连接检测器。
 *
 * <p>作用：判断当前客户端网络连接是否来自 ViaFabricPlus 通过 ViaBedrock 翻译的基岩版服务器。
 * 所有光照修复逻辑都必须先经过本检测器判断，避免误伤普通 Java 服务器或单人游戏。</p>
 *
 * <p>原理：ViaFabricPlus 连接基岩版服务器时，会在客户端的 Netty 网络管道（pipeline）中
 * 注册来自 {@code net.raphimc.viabedrock.*} 包的 handler。本类通过扫描管道 handler 的
 * 类名包前缀来识别 BE 连接，因此 <b>不需要在编译期强依赖 ViaFabricPlus 的内部 API</b>。</p>
 *
 * <p>后续若失效（例如 ViaBedrock 改包名），改为检测 ViaVersion 的 UserConnection 协议类型，
 * 或读取 ViaFabricPlus 公开 API。详见 docs/02-ARCHITECTURE.md 第 3.1 节。</p>
 */
public final class BedrockConnectionDetector {

    private static final Logger LOGGER = LoggerFactory.getLogger("light-repair/BedrockDetector");

    /**
     * ViaBedrock 的包前缀。命中即认为是 BE 连接。
     * 这是最关键的判定依据，若升级 ViaFabricPlus 后此处包名变化，需要同步修改。
     */
    private static final String VIABEDROCK_PACKAGE_PREFIX = "net.raphimc.viabedrock.";

    /**
     * 缓存的 BE 连接状态。{@link #isBedrockConnection()} 需要反射扫描网络管道，开销较大，
     * 不能放在光照引擎的热路径（每帧可能调用成千上万次）里。因此由
     * {@link #refreshCachedState()} 在连接状态变化的低频时机（客户端 tick）刷新此值，
     * 光照相关代码统一读取 {@link #isBedrockActive()} 这个廉价缓存。
     */
    private static volatile boolean bedrockActive = false;

    private BedrockConnectionDetector() {
    }

    /**
     * 读取缓存的 BE 连接状态（廉价，无反射、无管道扫描）。
     * 供光照引擎等高频调用点使用。
     *
     * @return true = 当前处于 ViaBedrock 基岩版翻译连接
     */
    public static boolean isBedrockActive() {
        return bedrockActive;
    }

    /**
     * 重新评估并刷新缓存状态。应在低频时机（如客户端 tick、连接切换）调用，
     * 不要放在每帧会被调用成千上万次的路径上。
     */
    public static void refreshCachedState() {
        bedrockActive = isBedrockConnection();
    }

    /**
     * 判断当前客户端是否处于 BE（基岩版）连接。
     *
     * <p>注意：本方法在客户端渲染线程/网络线程都可能被调用，只做轻量只读扫描。</p>
     *
     * @return true = 当前连接是 ViaBedrock 基岩版翻译连接；false = 非 BE 连接或检测失败
     */
    public static boolean isBedrockConnection() {
        final Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return false;
        }

        // Minecraft.getConnection() 返回 ClientPacketListener（客户端发包监听器），可能为空。
        final ClientPacketListener packetListener = minecraft.getConnection();
        if (packetListener == null) {
            return false;
        }

        // ClientPacketListener.getConnection() 返回真正的网络连接对象 net.minecraft.network.Connection。
        final Connection connection = packetListener.getConnection();
        if (connection == null) {
            return false;
        }

        try {
            // 注：MC 26.2 中 Connection.channel 为 private，无法直接访问。
            // 改用反射读取（字段名已由编译器确认就叫 channel）。
            final Channel channel = getChannelReflectively(connection);
            if (channel == null || channel.pipeline() == null) {
                return false;
            }

            for (Map.Entry<String, ChannelHandler> entry : channel.pipeline()) {
                if (entry == null || entry.getValue() == null) {
                    continue;
                }
                final String handlerClassName = entry.getValue().getClass().getName();
                if (handlerClassName.startsWith(VIABEDROCK_PACKAGE_PREFIX)) {
                    return true;
                }
            }
        } catch (Throwable throwable) {
            // 任何反射/管道访问异常都按“非 BE”处理，保证模组不会因检测器崩溃。
            LOGGER.warn("[Light-repair] 扫描网络管道失败，按非 BE 连接处理：{}", throwable.toString());
            return false;
        }

        return false;
    }

    /**
     * 反射读取 net.minecraft.network.Connection 的 private 字段 channel。
     *
     * <p>26.2 Mojang 映射下该字段为 private，无法直接访问，故用反射。
     * 字段名若随版本变化，需同步更新这里。</p>
     */
    private static Channel getChannelReflectively(final Connection connection) {
        try {
            final java.lang.reflect.Field channelField = Connection.class.getDeclaredField("channel");
            channelField.setAccessible(true);
            final Object value = channelField.get(connection);
            return value instanceof Channel channel ? channel : null;
        } catch (Throwable throwable) {
            LOGGER.warn("[Light-repair] 反射读取 Connection.channel 失败：{}", throwable.toString());
            return null;
        }
    }
}
