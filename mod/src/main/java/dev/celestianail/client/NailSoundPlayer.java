package dev.celestianail.client;

import dev.celestianail.NailSounds;
import dev.celestianail.client.render.CelestiaNailRenderer;
import dev.celestianail.entity.CelestiaNailEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.EntityBoundSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;

/** 天钉自身的声音（客户端）：升空全过程跟着天钉移动；悬浮时循环嗡鸣，跟着上下浮动。 */
public final class NailSoundPlayer {
    private NailSoundPlayer() { }

    private static double camGain(CelestiaNailEntity nail, double range) {
        double d = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition().distanceTo(nail.position().add(0, 18, 0));
        return Math.max(0, 1 - d / range);
    }

    public static void playRise(CelestiaNailEntity nail) {
        ClientImpactFx.logSound("rise", camGain(nail, 192));
        Minecraft.getInstance().getSoundManager().play(
                new EntityBoundSoundInstance(NailSounds.RISE.get(), SoundSource.HOSTILE, 1.0f, 1.0f, nail, nail.getId()));
    }

    public static void startHover(CelestiaNailEntity nail) {
        ClientImpactFx.logSound("hover_loop", camGain(nail, 160));
        Minecraft.getInstance().getSoundManager().play(new HoverSound(nail));
    }

    /** 在天钉腰部播一次声音（天钉异象用）。 */
    public static void playAt(CelestiaNailEntity nail, net.minecraft.sounds.SoundEvent sound, float volume, float pitch) {
        ClientImpactFx.logSound(sound.getLocation().getPath(), camGain(nail, 256));
        Minecraft.getInstance().getSoundManager().play(new net.minecraft.client.resources.sounds.SimpleSoundInstance(sound, SoundSource.HOSTILE,
                volume, pitch, RandomSource.create(), nail.getX(), CelestiaNailRenderer.tipY(nail, 0f) + 20, nail.getZ()));
    }

    /** 在指定位置播一次声音（地原胚质出现时）。 */
    public static void playAtPos(net.minecraft.world.phys.Vec3 p, net.minecraft.sounds.SoundEvent sound, float volume, float pitch) {
        ClientImpactFx.logSound(sound.getLocation().getPath(), 1);
        Minecraft.getInstance().getSoundManager().play(new net.minecraft.client.resources.sounds.SimpleSoundInstance(sound, SoundSource.PLAYERS,
                volume, pitch, RandomSource.create(), p.x, p.y, p.z));
    }

    /** 悬浮嗡鸣：天钉不在悬浮状态或被移除时自动停止。 */
    static final class HoverSound extends AbstractTickableSoundInstance {
        private final CelestiaNailEntity nail;

        HoverSound(CelestiaNailEntity nail) {
            super(NailSounds.HOVER_LOOP.get(), SoundSource.HOSTILE, RandomSource.create(nail.getId()));
            this.nail = nail;
            this.looping = true;
            this.delay = 0;
            this.volume = 1.0f;
            this.attenuation = SoundInstance.Attenuation.LINEAR;
            follow();
        }

        private void follow() {
            this.x = nail.getX();
            this.y = CelestiaNailRenderer.tipY(nail, 0f) + 20;
            this.z = nail.getZ();
        }

        @Override
        public void tick() {
            if (nail.isRemoved() || nail.getState() != CelestiaNailEntity.STATE_HOVERING) {
                stop();
                return;
            }
            follow();
        }
    }
}
