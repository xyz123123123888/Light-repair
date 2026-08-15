package dev.moxi.lightrepair.mixin.client;

import dev.moxi.lightrepair.detection.BedrockConnectionDetector;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 守护并修复 {@link LayerLightSectionStorage}，解决 ViaBedrock 的 block light 缺失问题。
 *
 * <p><b>背景</b>：ViaBedrock 翻译基岩版区块时丢弃了 block light 数据层（mask 空、长度 0），
 * 因此 {@code updatingSectionData} 中很多 section 的 {@link DataLayer} 为 null，且区块未被
 * 标记为“启用光照”。这会带来两个后果：</p>
 * <ul>
 *   <li><b>崩溃</b>：{@link net.minecraft.world.level.lighting.LightEngine#propagateIncreases()}
 *       处理传播队列时会对这些 section 调用 {@code getStoredLevel} / {@code setStoredLevel}，
 *       访问 null 的 {@link DataLayer} 抛 {@link NullPointerException}；</li>
 *   <li><b>发光的方块不发光</b>：
 *       {@code BlockLightEngine.checkNode} 先判断 {@code storingLightForSection}，因无数据层返回
 *       false 而跳过；即便通过，{@code getEmission} 还要判断 {@code lightOnInSection}，因区块未
 *       启用光照而返回 0。于是火把/萤石等放置后<b>完全不照亮周围</b>（表现为“像亮度拉到最低”）。</li>
 * </ul>
 *
 * <p><b>修复</b>：</p>
 * <ul>
 *   <li>{@code getStoredLevel}：数据层缺失时当作无光（返回 0），避免崩溃；</li>
 *   <li>{@code setStoredLevel}：数据层缺失时先创建一个全 0 层再写入，让发光方块的光照值
 *       能真正写入并传播，而非仅仅跳过；</li>
 *   <li>{@code storingLightForSection} / {@code lightOnInSection}：BE 连接下，对 <b>BLOCK 光照层</b>
 *       （{@code layer == LightLayer.BLOCK}）强制返回 true。这样光照引擎会正常扫描并传播火把等
 *       发光方块，而不依赖 ViaBedrock 是否发送了 block light 数据。均读取缓存的 BE 状态
 *       （{@link BedrockConnectionDetector#isBedrockActive()}），避免在热路径做昂贵的反射扫描。</li>
 * </ul>
 */
@Mixin(LayerLightSectionStorage.class)
public abstract class LayerLightSectionStorageMixin<M extends DataLayerStorageMap<M>> {

    @Shadow
    protected DataLayerStorageMap<M> updatingSectionData;

    /** 本存储对应的光照层（BLOCK 或 SKY）。用于只在 block light 层上做强制判定，避免影响天空光。 */
    @Shadow
    private LightLayer layer;

    /**
     * 读取光照级别前，若目标 section 没有数据层，则视为无光（返回 0）。
     *
     * @param blockPos 方块绝对坐标
     * @param cir      返回值回写点
     */
    @Inject(method = "getStoredLevel", at = @At("HEAD"), cancellable = true)
    private void lightRepair$guardGetStoredLevel(final long blockPos, final CallbackInfoReturnable<Integer> cir) {
        final long section = SectionPos.blockToSection(blockPos);
        if (updatingSectionData.getLayer(section) == null) {
            cir.setReturnValue(0);
        }
    }

    /**
     * 写入光照级别前，若目标 section 没有数据层，先创建一个全 0 数据层，
     * 保证后续 {@code DataLayer.set} 不会因 null 崩溃，且发光值能真实写入。
     *
     * @param blockPos 方块绝对坐标
     * @param level    待写入的光照级别
     * @param ci       回调信息（Mixin 框架注入，无需使用）
     */
    @Inject(method = "setStoredLevel", at = @At("HEAD"))
    private void lightRepair$ensureLayerBeforeWrite(final long blockPos, final int level, final CallbackInfo ci) {
        final long section = SectionPos.blockToSection(blockPos);
        if (updatingSectionData.getLayer(section) == null) {
            updatingSectionData.setLayer(section, new DataLayer());
        }
    }

    /**
     * BE 连接下，BLOCK 光照层的 section 一律视为“存储光照”。
     *
     * <p>ViaBedrock 未给 block light 提供数据层，导致 {@code storingLightForSection} 返回 false，
     * {@code BlockLightEngine.checkNode} 会直接跳过该方块，火把等发光方块永远不会被评估。
     * 这里强制返回 true，让光照引擎正常进入发光评估流程（配合上方 {code getStoredLevel} /
     * {@code setStoredLevel} 守卫，数据层缺失也不会崩溃）。</p>
     *
     * @param sectionPos 区块 section 坐标（long 编码）
     * @param cir        返回值回写点
     */
    @Inject(method = "storingLightForSection", at = @At("HEAD"), cancellable = true)
    private void lightRepair$forceStoringInBedrock(final long sectionPos, final CallbackInfoReturnable<Boolean> cir) {
        if (BedrockConnectionDetector.isBedrockActive() && layer == LightLayer.BLOCK) {
            cir.setReturnValue(true);
        }
    }

    /**
     * BE 连接下，BLOCK 光照层的 section 一律视为“已启用光照”。
     *
     * <p>{@code BlockLightEngine.getEmission} 只有在 {@code lightOnInSection == true} 时才返回
     * 方块发光值；ViaBedrock 未调用 {@code setLightEnabled}，该判定返回 false，导致发光值被当作 0。
     * 这里强制返回 true，让发光方块的发光值能被正确读取并传播。</p>
     *
     * @param sectionPos 区块 section 坐标（long 编码）
     * @param cir        返回值回写点
     */
    @Inject(method = "lightOnInSection", at = @At("HEAD"), cancellable = true)
    private void lightRepair$forceLightOnInSection(final long sectionPos, final CallbackInfoReturnable<Boolean> cir) {
        if (BedrockConnectionDetector.isBedrockActive() && layer == LightLayer.BLOCK) {
            cir.setReturnValue(true);
        }
    }
}