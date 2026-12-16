/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package mcopt.legacy;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import mcopt.metal.shade.LegacyFrame;
import mcopt.metal.shade.ShadeFrame;
import mcopt.metal.shade.ShadeLook;
import mcopt.metal.shade.clouds.ShadeClouds;
import mcopt.metal.shade.vl.ShadeVl;
import net.minecraft.client.CloudStatus;
import mcopt.metal.shade.shadow.Shadow1201;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.FluidTags;
import java.lang.foreign.ValueLayout;
import org.joml.Matrix4f;
import org.slf4j.Logger;

/**
 * The 26.x shading on 1.20.1 (milestone 3 of PORT_PLAN.md: the 26.x M1 look). Per frame, at the start of
 * LevelRenderer.renderLevel, fills a ShadeFrame from the game (LegacyFrame), renders the sun's shadow map (Shadow1201,
 * milestone 4) and the sky-view LUT; then the chunk and entity shaders light themselves with it (ShadeTerrain) and the
 * overworld sky is the 26.x atmosphere (renderSky). -Dmcopt.shade.shadows=false keeps the light without shadows. Off with
 * -Dmcopt.shade=false, outside the overworld (vanilla's look there, as the 26.x M1 kept it), and if its Metal code didn't build.
 */
public final class Shade1201 {
	private static final Logger LOG = LogUtils.getLogger();
	private static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("mcopt.shade", "true"));
	private static final LegacyFrame FRAME = new LegacyFrame();
	private static final boolean SHADOWS = Boolean.parseBoolean(System.getProperty("mcopt.shade.shadows", "true"));
	private static Shadow1201 shadows;
	private static String shadeCommon, waterLibrary;
	/** The 26.x volumetric clouds built (mm_clouds_init); cloudsOn: they drew this frame (vanilla's are off then). */
	private static boolean clouds;
	/** The 26.x light shafts built (mm_vl_init), and this frame's inputs for them (endLevel). */
	private static boolean vl, vlFrame;
	private static float vlHumidity = 0.6f;
	private static double vlSurface = Double.NaN;
	static volatile boolean cloudsOn;
	private static final ShadeFrame CLOUD_FRAME = new ShadeFrame();
	private static int CLOUD_FRAME_W = 1, CLOUD_FRAME_H = 1;
	private static float waterSurfaceRel;
	private static final boolean WATER = Boolean.parseBoolean(System.getProperty("mcopt.shade.water", "true"));
	/** water.metal ShadeWaterParams, packed per frame (state.x is set natively). */
	private static final MemorySegment WATER_PARAMS = Arena.global().allocate(176, 16);
	private static final float[] STILL = new float[4], FLOW = new float[4];
	/** This frame is shaded: overworld, frame packed. Read by MetalGL per chunk draw (McoptShade) and by the sky hook. */
	static volatile boolean on;
	/** This frame is the Nether or the End shaded (Dims1201): the sky pass draws through the game's thick fog there. */
	private static volatile boolean dimsOn;
	/** For ClientLevel.getShade: vanilla's per-face darkening off while the shading lights faces itself. */
	public static volatile boolean faceShadeOff;
	private static int frameIndex;

	private Shade1201() {
	}

	/** After Metal starts (MetalGL.init): builds the LUT and sky passes. Failure leaves the game vanilla-looking on Metal. */
	static void init(long ctx) {
		if (!ENABLED) {
			LOG.info("[Metal Shaders] -Dmcopt.shade=false: vanilla look");
			return;
		}
		try (Arena a = Arena.ofConfined()) {
			String common = resource("/mcopt/shade/shade_common.metal");
			String lut = common + "\n" + resource("/mcopt/legacy/lut.metal");
			// the clouds' consumers (shade_clouds.metal) read struct ShadeLook: with the terrain and the sky in every library
			// ...and the Nether's and the End's light, fog and sky (shade_dims.metal, over shade_m2.metal's helpers)
			String look = resource("/mcopt/shade/shade_look.metal") + "\n" + resource("/mcopt/shade/shade_clouds.metal") + "\n"
				+ resource("/mcopt/shade/shade_m2.metal") + "\n" + resource("/mcopt/shade/shade_dims.metal");
			String sky = common + "\n" + look + "\n" + resource("/mcopt/legacy/sky.metal");
			MemorySegment err = a.allocate(8192);
			if (Mm.shadeInit(ctx, Mm.cstr(a, lut), Mm.cstr(a, sky), err) != 0) {
				LOG.error("[Metal Shaders] the shading didn't build, vanilla look: {}", err.getString(0));
				return;
			}
			shadeCommon = common + "\n" + look;
			faceShadeOff = true;
			if (SHADOWS) {
				err.setString(0, "");
				if (Mm.shadowInit(ctx, Mm.cstr(a, resource("/mcopt/legacy/shadow.metal")), Shadow1201.RES, err) == 0) shadows = new Shadow1201();
				else LOG.error("[Metal Shaders] the shadow map didn't build, no shadows: {}", err.getString(0));
			}
			if (WATER) {
				err.setString(0, "");
				if (Mm.waterInit(ctx, err) == 0) {
					// the 26.x water module on the M1 path: what it needs of the art layer, clouds and dims libraries (null look),
					// without screen-space reflections (no depth pyramid yet) or the baked waves (analytic waves instead)
					StringBuilder w = new StringBuilder("#define SHADE_WATER 1\n#define SHADE_CAUSTICS 1\n#define SHADE_FOAM 1\n");
					for (String part : new String[] {"/mcopt/shade/shade_common.metal", "/mcopt/shade/shade_look.metal", "/mcopt/shade/shade_clouds.metal",
						"/mcopt/shade/shade_m2.metal", "/mcopt/shade/shade_dims.metal", "/mcopt/shade/water.metal", "/mcopt/legacy/water.metal"}) {
						w.append(resource(part)).append('\n');
					}
					waterLibrary = w.toString();
				} else {
					LOG.error("[Metal Shaders] the water didn't build, vanilla-lit water: {}", err.getString(0));
				}
			}
			if (ShadeClouds.enabled()) {
				err.setString(0, "");
				clouds = MetalGL.cloudsInit(a, ShadeClouds.source(), err) == 0;
				if (!clouds) LOG.error("[Metal Shaders] the clouds didn't build, vanilla clouds: {}", err.getString(0));
			}
			if (ShadeVl.enabled() && waterLibrary != null) { // (the depth flip it reads is the water's: mm_water_init)
				err.setString(0, "");
				vl = MetalGL.vlInit(a, ShadeVl.source(), err) == 0;
				if (!vl) LOG.error("[Metal Shaders] the light shafts didn't build, none: {}", err.getString(0));
			}
			LOG.info("[Metal Shaders] shading on (26.x lighting, sky, fog and tone curve; shadows {}, water {}, clouds {}, light shafts {})",
				shadows != null ? "on" : "off", waterLibrary != null ? "on" : "off", clouds ? "on" : "off", vl ? "on (" + ShadeVl.describe() + ")" : "off");
		} catch (Throwable t) {
			LOG.error("[Metal Shaders] the shading didn't start, vanilla look", t);
		}
	}

	/** The chunk shaders' library with the 26.x water module (ShadeTerrain), or null without the water. */
	static String waterLibrary() {
		return waterLibrary;
	}

	/** shade_common.metal for the chunk shaders while the shading runs, else null (GlslMsl leaves them vanilla). */
	static String shadeCommon() {
		return shadeCommon;
	}

	private static String resource(String path) throws IOException {
		try (InputStream in = Shade1201.class.getResourceAsStream(path)) {
			if (in == null) throw new IOException(path + " missing from the mod jar");
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	/** LevelRenderer.renderLevel HEAD. */
	public static void beginLevel(PoseStack poseStack, float partialTick, Camera camera, Matrix4f projection) {
		if (!MetalGL.active || shadeCommon == null) {
			on = false;
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		ClientLevel level = mc.level;
		long address = MetalGL.shadeFrame();
		if (level == null || address == 0) {
			on = false;
			return;
		}
		LegacyFrame f = FRAME;
		boolean overworld = level.effects().skyType() == DimensionSpecialEffects.SkyType.NORMAL;
		// the Nether and the End (Dims1201): by their dimension key, so a datapack dimension keeps vanilla's look
		int dim = overworld ? LegacyFrame.DIM_OVERWORLD : !Dims1201.ENABLED ? LegacyFrame.DIM_VANILLA
			: level.dimension() == Level.NETHER ? LegacyFrame.DIM_NETHER : level.dimension() == Level.END ? LegacyFrame.DIM_END : LegacyFrame.DIM_VANILLA;
		boolean dims = dim == LegacyFrame.DIM_NETHER || dim == LegacyFrame.DIM_END;
		f.dimension = dim;
		f.exposureOverride = 0f;
		f.view.set(poseStack.last().pose());
		f.proj.set(projection);
		Vec3 eye = camera.getPosition();
		f.cameraX = eye.x;
		f.cameraY = eye.y;
		f.cameraZ = eye.z;
		f.sunAngle = level.getSunAngle(partialTick);
		f.moonPhase = level.getMoonPhase();
		f.rain = level.getRainLevel(partialTick);
		f.thunder = level.getThunderLevel(partialTick);
		f.starBrightness = level.getStarBrightness(partialTick);
		f.partialTick = partialTick;
		f.gameTimeSeconds = ((level.getGameTime() % 72000L) + partialTick) / 20f;
		f.eyeSkyLight = level.getBrightness(LightLayer.SKY, camera.getBlockPosition());
		f.nightVision = mc.player != null && mc.player.hasEffect(MobEffects.NIGHT_VISION) ? 1f : 0f;
		f.width = mc.getWindow().getWidth();
		f.height = mc.getWindow().getHeight();
		f.frameIndex = frameIndex++;
		Vec3 skyColor = level.getSkyColor(eye, partialTick);
		f.skyColorR = (float) skyColor.x;
		f.skyColorG = (float) skyColor.y;
		f.skyColorB = (float) skyColor.z;

		// fog: the game's colour wins under water, in lava and powder snow, and with blindness or darkness (last frame's
		// values: the game sets this frame's later in renderLevel)
		FogType fluid = camera.getFluidInCamera();
		f.fogType = fluid == FogType.WATER ? LegacyFrame.FOG_WATER : fluid == FogType.LAVA ? LegacyFrame.FOG_LAVA
			: fluid == FogType.POWDER_SNOW ? LegacyFrame.FOG_POWDER_SNOW : LegacyFrame.FOG_AIR;
		boolean blind = camera.getEntity() instanceof LivingEntity e && (e.hasEffect(MobEffects.BLINDNESS) || e.hasEffect(MobEffects.DARKNESS));
		float[] fog = RenderSystem.getShaderFogColor();
		f.fogColor[0] = fog[0];
		f.fogColor[1] = fog[1];
		f.fogColor[2] = fog[2];
		f.fogColor[3] = f.fogType != LegacyFrame.FOG_AIR || blind ? 1f : 0f;
		f.fogStart = RenderSystem.getShaderFogStart();
		f.fogEnd = RenderSystem.getShaderFogEnd();

		f.prepare();
		if (dims) Dims1201.update(f, level, camera.getBlockPosition());
		else if (overworld) Dims1201.overworld(f, level, camera.getBlockPosition(), cloudsOn);
		boolean shadowed = (overworld || dim == LegacyFrame.DIM_END) && shadows != null && shadows.prepare(f, camera.getLookVector());
		if (!shadowed) f.shadows = false;
		f.pack(MemorySegment.ofAddress(address).reinterpret(LegacyFrame.SIZE));
		if (waterLibrary != null) waterParams(mc, level, camera, fluid, f.rain);
		if (shadowed) shadows.render();
		MetalGL.shadeLut();
		long look = MetalGL.look();
		boolean cloudy = clouds && overworld && look != 0 && mc.options.getCloudsType() != CloudStatus.OFF;
		if (overworld) f.cloudFrame(CLOUD_FRAME);
		CLOUD_FRAME_W = f.width;
		CLOUD_FRAME_H = f.height;
		// the light shafts (endLevel): not through lava, powder snow or blindness (the game's fog replaces the air there)
		vlFrame = vl && overworld && (fluid == FogType.NONE || fluid == FogType.WATER) && !(f.fogColor[3] > 0.5f && fluid != FogType.WATER);
		if (vlFrame) {
			var biome = level.getBiome(camera.getBlockPosition()).value();
			vlHumidity = ShadeVl.biomeHumidity(biome.getBaseTemperature(), biome.hasPrecipitation());
			vlSurface = fluid == FogType.WATER ? camera.getPosition().y + waterSurfaceRel : Double.NaN;
		} else {
			ShadeVl.reset();
		}
		cloudsOn = look != 0 && ShadeClouds.update(cloudy ? CLOUD_FRAME : null, level.getDayTime(), partialTick, level.effects().getCloudHeight(), f.width,
			f.height, MemorySegment.ofAddress(look).reinterpret(ShadeLook.SIZE), MetalGL.CLOUDS);
		if (dims && look != 0) Dims1201.pack(MemorySegment.ofAddress(look).reinterpret(ShadeLook.SIZE), f, blind);
		else if (overworld && look != 0) Dims1201.packAurora(MemorySegment.ofAddress(look).reinterpret(ShadeLook.SIZE));
		on = overworld || dims && look != 0;
		dimsOn = on && dims;
	}

	/** Packs water.metal's ShadeWaterParams for this frame: the water sprites, the surface above an eye under water, weather. */
	private static void waterParams(Minecraft mc, ClientLevel level, Camera camera, FogType fluid, float rain) {
		TextureAtlas atlas = mc.getModelManager().getAtlas(TextureAtlas.LOCATION_BLOCKS);
		rect(atlas.getSprite(new ResourceLocation("block/water_still")), STILL);
		rect(atlas.getSprite(new ResourceLocation("block/water_flow")), FLOW);
		MemorySegment p = WATER_PARAMS;
		p.fill((byte) 0);
		for (int i = 0; i < 4; i++) {
			p.set(ValueLayout.JAVA_FLOAT_UNALIGNED, 4L * i, STILL[i]);
			p.set(ValueLayout.JAVA_FLOAT_UNALIGNED, 16 + 4L * i, FLOW[i]);
		}
		float surfaceY = 0f;
		waterSurfaceRel = 0f;
		if (fluid == FogType.WATER) { // the surface above the eye: the top of the water column the camera is in
			BlockPos.MutableBlockPos b = camera.getBlockPosition().mutable();
			for (int i = 0; i < 64 && level.getFluidState(b).is(FluidTags.WATER); i++) b.move(0, 1, 0);
			b.move(0, -1, 0);
			surfaceY = (float) (b.getY() + level.getFluidState(b).getHeight(level, b) - camera.getPosition().y);
			waterSurfaceRel = surfaceY;
		}
		float[] v = {
			0f, surfaceY, rain, 0f,       // state: x set natively, y surface above the eye, z wetness, w no baked waves
			1f, 0f, 1f, 1f,              // tune: waves, screen reflections off, reflections, caustics
			0f, 0.45f, 0.5f, 1f,         // swell (its code isn't compiled in)
			-1f, 0.75f, 0.55f, 2f,       // swell2: no open-water map, mirror calm, calm, ripple (the 26.x defaults)
			0.45f, 1.5f, 0.3f, 0f,       // swell3: swell share, glitter, glint sharpness, no reflection reprojection
			0f, 0f, 0f, 0f,              // rhist: off
			0f, 1f, 0f, 2.5f,            // mirror: x off, reflection filter, no panorama, caustics' gain from above
			0f, 0f, 0f, 0f,              // far water: off
			0f, 0f, 1f, 0f};             // drift: none
		for (int i = 0; i < v.length; i++) p.set(ValueLayout.JAVA_FLOAT_UNALIGNED, 32 + 4L * i, v[i]);
		MetalGL.waterParams(p.address());
	}

	private static void rect(TextureAtlasSprite s, float[] out) {
		out[0] = s.getU0();
		out[1] = s.getV0();
		out[2] = s.getU1();
		out[3] = s.getV1();
	}

	/** LevelRenderer.renderClouds HEAD: true to skip vanilla's clouds (the 26.x clouds drew this frame). */
	public static boolean replaceClouds() {
		return on && cloudsOn;
	}

	/** LevelRenderer.renderChunkLayer HEAD: before translucent terrain, the water's copy of the opaque scene. */
	public static void beforeChunkLayer(RenderType type) {
		if (on && waterLibrary != null && type == RenderType.translucent()) MetalGL.waterCapture();
	}

	/** LevelRenderer.renderLevel RETURN: what follows (the hand, the GUI) keeps vanilla's look. */
	public static void endLevel() {
		if (on && vlFrame) {
			vlFrame = false;
			if (!ShadeVl.render(CLOUD_FRAME, vlHumidity, vlSurface, CLOUD_FRAME_W, CLOUD_FRAME_H, MetalGL.VL)) ShadeVl.reset();
		}
		on = false;
	}

	/** LevelRenderer.renderSky HEAD: true if the shaded sky was drawn (vanilla's is then skipped). */
	public static boolean drawSky(Camera camera, boolean foggy) {
		if (!on || foggy && !dimsOn) return false;
		FogType fluid = camera.getFluidInCamera();
		if (fluid == FogType.LAVA || fluid == FogType.POWDER_SNOW) return false;
		MetalGL.shadeSky();
		return true;
	}
}
