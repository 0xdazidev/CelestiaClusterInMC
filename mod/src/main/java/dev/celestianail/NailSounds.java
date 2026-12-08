package dev.celestianail;

import net.minecraft.sounds.SoundEvent;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/** 天钉的音效（文件由 tools/audio/make_sounds.py 生成，素材来源见 assets/audio_src/freesound/credits.tsv）。 */
public final class NailSounds {
    public static final DeferredRegister<SoundEvent> SOUNDS = DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, CelestiaNailMod.MODID);

    public static final RegistryObject<SoundEvent> CALLER_LOCK = reg("caller_lock");
    public static final RegistryObject<SoundEvent> STAR_APPEAR = reg("star_appear");
    public static final RegistryObject<SoundEvent> CHARGE = reg("charge");
    public static final RegistryObject<SoundEvent> REVEAL = reg("reveal");
    public static final RegistryObject<SoundEvent> FALL_ROAR = reg("fall_roar");
    public static final RegistryObject<SoundEvent> SONIC_BOOM = reg("sonic_boom");
    public static final RegistryObject<SoundEvent> IMPACT_NEAR = reg("impact_near");
    public static final RegistryObject<SoundEvent> IMPACT_FAR = reg("impact_far");
    public static final RegistryObject<SoundEvent> RISE = reg("rise");
    public static final RegistryObject<SoundEvent> HOVER_LOOP = reg("hover_loop");
    /** 圣土块冒出来时的电流杂音（tools/audio/make_glitch_sound.py 合成）。 */
    public static final RegistryObject<SoundEvent> SANCT_GLITCH = reg("sanct_glitch");
    /** 圣土化荒原的风（无缝循环，tools/audio/make_wind_sound.py 合成）。 */
    public static final RegistryObject<SoundEvent> SANCT_WIND = reg("sanct_wind");

    /** 灾变的环境声（tools/audio/make_storm_sounds.py 合成）：大风、龙卷风的轰鸣、浓雾里的低鸣、时空错位的一声。 */
    public static final RegistryObject<SoundEvent> STORM_WIND = reg("storm_wind");
    public static final RegistryObject<SoundEvent> TORNADO_ROAR = reg("tornado_roar");
    public static final RegistryObject<SoundEvent> RIFT_DRONE = reg("rift_drone");
    public static final RegistryObject<SoundEvent> RIFT_SLIP = reg("rift_slip");

    /** 7.3 新打击模式音效（tools/audio/make_strike73_sounds.py 合成）。 */
    public static final RegistryObject<SoundEvent> STRIKE73_LAUNCH = reg("strike73_launch");
    public static final RegistryObject<SoundEvent> STRIKE73_PORTAL = reg("strike73_portal");
    public static final RegistryObject<SoundEvent> STRIKE73_FALL = reg("strike73_fall");
    public static final RegistryObject<SoundEvent> STRIKE73_IMPACT = reg("strike73_impact");
    public static final RegistryObject<SoundEvent> STRIKE73_IMPACT_FAR = reg("strike73_impact_far");

    private NailSounds() { }

    private static RegistryObject<SoundEvent> reg(String name) {
        return SOUNDS.register(name, () -> SoundEvent.createVariableRangeEvent(CelestiaNailMod.id(name)));
    }
}
