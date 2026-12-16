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
import mcopt.metal.shade.shadow.Shadow1201;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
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
	private static String shadeCommon;
	/** This frame is shaded: overworld, frame packed. Read by MetalGL per chunk draw (McoptShade) and by the sky hook. */
	static volatile boolean on;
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
			String sky = common + "\n" + resource("/mcopt/legacy/sky.metal");
			MemorySegment err = a.allocate(8192);
			if (Mm.shadeInit(ctx, Mm.cstr(a, lut), Mm.cstr(a, sky), err) != 0) {
				LOG.error("[Metal Shaders] the shading didn't build, vanilla look: {}", err.getString(0));
				return;
			}
			shadeCommon = common;
			faceShadeOff = true;
			if (SHADOWS) {
				err.setString(0, "");
				if (Mm.shadowInit(ctx, Mm.cstr(a, resource("/mcopt/legacy/shadow.metal")), Shadow1201.RES, err) == 0) shadows = new Shadow1201();
				else LOG.error("[Metal Shaders] the shadow map didn't build, no shadows: {}", err.getString(0));
			}
			LOG.info("[Metal Shaders] shading on (26.x lighting, sky, fog and tone curve; shadows {})", shadows != null ? "on" : "off");
		} catch (Throwable t) {
			LOG.error("[Metal Shaders] the shading didn't start, vanilla look", t);
		}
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
		f.dimension = overworld ? LegacyFrame.DIM_OVERWORLD : LegacyFrame.DIM_VANILLA;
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
		boolean shadowed = overworld && shadows != null && shadows.prepare(f, camera.getLookVector());
		if (!shadowed) f.shadows = false;
		f.pack(MemorySegment.ofAddress(address).reinterpret(LegacyFrame.SIZE));
		if (shadowed) shadows.render();
		MetalGL.shadeLut();
		on = overworld;
	}

	/** LevelRenderer.renderLevel RETURN: what follows (the hand, the GUI) keeps vanilla's look. */
	public static void endLevel() {
		on = false;
	}

	/** LevelRenderer.renderSky HEAD: true if the shaded sky was drawn (vanilla's is then skipped). */
	public static boolean drawSky(Camera camera, boolean foggy) {
		if (!on || foggy) return false;
		FogType fluid = camera.getFluidInCamera();
		if (fluid == FogType.LAVA || fluid == FogType.POWDER_SNOW) return false;
		MetalGL.shadeSky();
		return true;
	}
}
