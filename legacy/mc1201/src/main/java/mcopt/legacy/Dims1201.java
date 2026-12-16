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

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;

import mcopt.metal.shade.LegacyFrame;
import mcopt.metal.shade.ShadeSky;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;

/**
 * 1.20.1: the 26.x Nether and End looks (mcopt.metal.shade.dims.ShadeDims, bible E24 / E25) on the M1 path. Once per frame,
 * after LegacyFrame.prepare and before its pack: the Nether's five biome palettes (smoothed) give the ambient, the fog's colour
 * and density and the lava's up-light; the End has a fixed ivory key light ("a dead star", 55 degrees up, shadowed), a
 * lavender ambient, a thin haze, the sky palette and the boss fight's thicker fog. ShadeFrame.horizon[0..7] carries the palette
 * (shade_dims.metal SHADE_DP_*), ShadeLook.dimTint the fog density, the lava sea level, the render-distance border and the
 * kind. 1.20.1 has no End flash (its light stays off); the settings screen's gains (mcopt.shade.user.*) apply live. In the overworld: the
 * aurora (ShadeDims.overworld): how strong it is tonight from the biome's cold, the night's roll and the time and rain, and a
 * faint green in the night's ambient while it shows; ShadeLook.night.z carries it to the sky (sky.metal, shadeAurora).
 * -Dmcopt.shade.aurora: auto (default: clear nights in cold biomes, fainter in cool ones), always, rare, off. Render thread only.
 */
final class Dims1201 {
	/** -Dmcopt.shade.dims (default true): false keeps vanilla's look in the Nether and the End. */
	static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("mcopt.shade.dims", "true"));
	/** The exposure the palettes are authored for; the End's is -0.4 EV of it (ShadeDims.E_REF, END_EXPOSURE). */
	private static final float E_REF = 0.86f, END_EXPOSURE = 0.76f;
	private static final int[][] NETHER_HEX = {
		{0x3A0F08, 0x7A2A14, 0xFF6A1E}, // nether wastes
		{0x3A0610, 0x8A1E2A, 0xFFB060}, // crimson forest
		{0x0A2A2E, 0x1E6E6A, 0x5A2A7A}, // warped forest
		{0x0E2A33, 0x2E7A8A, 0x3FE0FF}, // soul sand valley
		{0x2E2C33, 0x6A6A72, 0xCFCFD6}, // basalt deltas
	};
	private static final float[] NETHER_DENSITY = {1.0f, 1.15f, 1.05f, 1.2f, 1.3f};
	private static final float[] NETHER_LAVA = {1.0f, 0.8f, 0.45f, 0.35f, 0.7f};
	private static final float NETHER_AMBIENT = 0.26f, NETHER_FOG_GAIN = 3.0f, NETHER_LAVA_UP = 0.55f, NETHER_LAVA_Y = 31f, NETHER_SIGMA = 1.2f;
	private static final float END_KEY = 0.72f, END_AMBIENT = 0.135f, END_FOG = 0.05f, END_FOG_SIGMA = 0.0045f;
	private static final float[] END_LIGHT;
	static {
		double e = Math.toRadians(55.0), a = Math.toRadians(30.0);
		END_LIGHT = new float[] {(float) (Math.cos(e) * Math.sin(a)), (float) Math.sin(e), (float) (Math.cos(e) * Math.cos(a))};
	}
	/** struct ShadeLook offsets (shade_look.metal). */
	private static final int NIGHT = 672, CLOCK2 = 704, DIM_TINT = 752, FLASH = 768, LOOK_EM = 1248;

	private static final float[] netherW = {1f, 0f, 0f, 0f, 0f};
	private static int lastDim = -1;
	private static float fogEnd = 96f, fogDensity, bossFogWeight;
	private static boolean bossFog;
	private static long lastNanos, startNanos, auroraNanos;
	/** mcopt.shade.aurora (live: the settings screen sets it): 0 off, 1 auto, 2 always, 3 rare (DimsConfig.AURORA). */
	private static int auroraMode() {
		return switch (System.getProperty("mcopt.shade.aurora", "auto").trim().toLowerCase(java.util.Locale.ROOT)) {
			case "off", "false" -> 0;
			case "always", "on", "true" -> 2;
			case "rare" -> 3;
			default -> 1;
		};
	}
	private static float cold, aurora;
	private static int sampleTick;

	private Dims1201() {
	}

	/** The dimension's light, ambient, palette and exposure into f (prepared, not yet packed). */
	static void update(LegacyFrame f, ClientLevel level, BlockPos camera) {
		long now = System.nanoTime();
		if (startNanos == 0) startNanos = now;
		float dt = lastNanos == 0 ? 0f : Math.min((now - lastNanos) * 1e-9f, 1f);
		lastNanos = now;
		boolean changed = lastDim != f.dimension;
		lastDim = f.dimension;
		if (changed) bossFogWeight = 0f;
		float k = changed ? 1f : 1f - (float) Math.exp(-dt / 3f);
		fogEnd += (Math.max(f.fogEnd, 8f) - fogEnd) * k;
		ShadeSky.Result s = f.sky();
		for (int i = 0; i < 8; i++) Arrays.fill(s.horizon[i], 0f);
		f.exposureOverride = f.dimension == LegacyFrame.DIM_END ? E_REF * END_EXPOSURE : E_REF;
		if (f.dimension == LegacyFrame.DIM_NETHER) nether(s, level, camera, k);
		else end(s, dt);
	}

	private static void nether(ShadeSky.Result s, ClientLevel level, BlockPos camera, float k) {
		Holder<Biome> h = level.getBiome(camera);
		int b = h.is(Biomes.CRIMSON_FOREST) ? 1 : h.is(Biomes.WARPED_FOREST) ? 2 : h.is(Biomes.SOUL_SAND_VALLEY) ? 3 : h.is(Biomes.BASALT_DELTAS) ? 4 : 0;
		for (int i = 0; i < 5; i++) netherW[i] += ((i == b ? 1f : 0f) - netherW[i]) * k;
		float[] fog = new float[3], amb = new float[3], acc = new float[3];
		float density = 0f, lava = 0f, fogLuma = 0f;
		for (int i = 0; i < 5; i++) {
			float w = netherW[i];
			if (w < 1e-4f) continue;
			addChroma(fog, NETHER_HEX[i][0], w);
			fogLuma += luma(srgbLin(NETHER_HEX[i][0])) * w;
			addChroma(amb, NETHER_HEX[i][1], w);
			addChroma(acc, NETHER_HEX[i][2], w);
			density += NETHER_DENSITY[i] * w;
			lava += NETHER_LAVA[i] * w;
		}
		float[] warm = {1.0f, 0.9f, 0.8f};
		for (int c = 0; c < 3; c++) amb[c] = 0.5f * amb[c] + 0.5f * warm[c];
		setLuma(amb, NETHER_AMBIENT * user("netherLight") / E_REF);
		float[] up = amb.clone();
		scale(up, 0.85f); // the ceiling's light from above a little dimmer; lava fills from below (shader)
		copy3(up, s.ambientSky);
		copy3(amb, s.ambientGround);
		copy3(amb, s.ambientToward);
		copy3(amb, s.ambientAway);
		Arrays.fill(s.light, 0f);
		s.sunLight = false;
		float glow = NETHER_FOG_GAIN * user("netherFogGlow");
		setLuma(fog, fogLuma * glow / E_REF);
		copy3(fog, s.horizon[0]);
		float[] lavaC = {1.0f, 0.27f, 0.05f};
		setLuma(lavaC, NETHER_LAVA_UP * user("lavaGlow") / E_REF * lava);
		copy3(lavaC, s.horizon[1]);
		setLuma(acc, fogLuma * glow / E_REF);
		copy3(acc, s.horizon[2]);
		fogDensity = NETHER_SIGMA / Math.max(fogEnd, 16f) * density * user("netherFog");
		bossFog = false;
	}

	private static void end(ShadeSky.Result s, float dt) {
		float[] key = srgbLin(0xC7B8FF);
		float keyY = Math.max(luma(key), 1e-6f);
		for (int c = 0; c < 3; c++) key[c] = 0.30f * key[c] / keyY + 0.70f;
		float light = user("endLight");
		scale(key, END_KEY * light / E_REF);
		copy3(key, s.light);
		s.sunLight = true;
		System.arraycopy(END_LIGHT, 0, s.lightDir, 0, 3);
		float[] amb = srgbLin(0xB4A1E0);
		float ambientY = END_AMBIENT * light / E_REF;
		setLuma(amb, ambientY);
		copy3(amb, s.ambientSky);
		float[] ground = amb.clone();
		scale(ground, 0.55f);
		copy3(ground, s.ambientGround);
		float[] side = srgbLin(0xFFE1B8);
		setLuma(side, ambientY);
		for (int c = 0; c < 3; c++) side[c] = 0.8f * (0.88f * amb[c] + 0.12f * side[c]);
		copy3(side, s.ambientToward);
		copy3(side, s.ambientAway);
		float[] fog = srgbLin(0x1A1030);
		setLuma(fog, END_FOG / E_REF);
		copy3(fog, s.horizon[0]);
		float sky = user("endSky");
		putSky(s.horizon[2], 0x07050F, sky);
		putSky(s.horizon[3], 0x1C1230, sky);
		putSky(s.horizon[4], 0x9A6AFF, sky);
		putSky(s.horizon[5], 0x6AE0FF, sky);
		putSky(s.horizon[6], 0x6A3FA0, 0.7f * sky); // the nebula a little fainter
		putSky(s.horizon[7], 0x2F7F8F, 0.6f * sky);
		bossFog = Minecraft.getInstance().gui.getBossOverlay().shouldCreateWorldFog();
		bossFogWeight += ((bossFog ? 1f : 0f) - bossFogWeight) * (1f - (float) Math.exp(-dt / 1.5f));
		fogDensity = END_FOG_SIGMA * user("endFog") * (1f + 0.5f * bossFogWeight);
	}

	/**
	 * ShadeLook's dimension fields (after the clouds packed theirs): dimTint (fog density, lava sea level, the render-distance
	 * border in blocks, the kind: 1 Nether, 2 End, 3 End under the boss's fog), no flash, no aurora, the sky's slow clock.
	 */
	static void pack(MemorySegment look, LegacyFrame f, boolean vanillaFog) {
		boolean nether = f.dimension == LegacyFrame.DIM_NETHER;
		float border = Minecraft.getInstance().options.getEffectiveRenderDistance() * 16f;
		put4(look, DIM_TINT, vanillaFog ? 0f : fogDensity, NETHER_LAVA_Y, border, nether ? 1 : bossFog ? 3 : 2);
		put4(look, FLASH, 0f, 1f, 0f, 0f);
		look.set(ValueLayout.JAVA_FLOAT_UNALIGNED, NIGHT + 8, 0f);
		// the End's black hole (ShadeLook.lookEm.z, w: its shadow's angular radius, 0 = the eclipse; its disk's brightness),
		// as the 26.x ShadeLook.blackHoleRadius packs them; read live (the settings screen)
		if (!nether) {
			float radius = switch (System.getProperty("mcopt.shade.blackHole", "off").trim().toLowerCase(java.util.Locale.ROOT)) {
				case "small" -> 0.0349f;
				case "large" -> 0.0698f;
				default -> 0f;
			};
			look.set(ValueLayout.JAVA_FLOAT_UNALIGNED, LOOK_EM + 8, radius);
			look.set(ValueLayout.JAVA_FLOAT_UNALIGNED, LOOK_EM + 12, Math.min(user("blackHoleDisk"), 4f));
		}
		look.set(ValueLayout.JAVA_FLOAT_UNALIGNED, CLOCK2, (float) (((System.nanoTime() - startNanos) * 1e-9) % 65536.0));
	}

	/**
	 * The overworld's aurora (the 26.x ShadeDims.overworld) into f (prepared, not yet packed): the biome's cold sampled every
	 * 8th frame, tonight's roll (Aurora1201), night and dry, eased over ~4 s; a faint green in the sky's ambient while it shows.
	 * clouds: the 26.x clouds drew last frame (their weather then decides which nights are clear).
	 */
	static void overworld(LegacyFrame f, ClientLevel level, BlockPos camera, boolean clouds) {
		long now = System.nanoTime();
		if (startNanos == 0) startNanos = now;
		boolean snap = auroraNanos == 0;
		float dt = snap ? 0f : Math.min((now - auroraNanos) * 1e-9f, 1f);
		auroraNanos = now;
		int mode = auroraMode();
		if (mode == 0) {
			aurora = 0f;
			return;
		}
		if ((sampleTick++ & 7) == 0 || snap) {
			float t = level.getBiome(camera).value().getBaseTemperature();
			float target = t < 0.05f ? 1f : t < 0.3f ? 0.6f : 0f;
			cold = snap ? target : cold + (target - cold) * (1f - (float) Math.exp(-8f * dt / 6f));
		}
		long day = Math.floorDiv(level.getDayTime() - 6000L, 24000L); // a night belongs to the day it starts in
		int tonight = mcopt.metal.shade.dims.Aurora1201.tonight(day, clouds);
		float chance = (tonight & mcopt.metal.shade.dims.Aurora1201.MILD) != 0 ? 1f : 0f;
		float coldNight = (tonight & mcopt.metal.shade.dims.Aurora1201.COLD) != 0 ? 1f : 0f;
		float want = switch (mode) {
			case 2 -> 1f;
			case 3 -> cold * chance;
			default -> Math.max(cold * coldNight, 0.5f * chance);
		};
		float sun = f.sunY(), night = 1f - smooth(-0.22f, -0.06f, sun);
		want *= night * (1f - f.rain);
		float k = snap ? 1f : 1f - (float) Math.exp(-dt / 4f);
		aurora += (want - aurora) * k;
		if (aurora > 1e-3f) {
			float[] a = f.sky().ambientSky;
			float l = 0.2126f * a[0] + 0.7152f * a[1] + 0.0722f * a[2];
			float g = aurora * user("auroraBrightness") * Math.max(l, 1e-5f) * 0.9f;
			a[0] += g * 0.25f;
			a[1] += g * 1.0f;
			a[2] += g * 0.55f;
		}
	}

	/** The aurora's ShadeLook fields: its strength (night.z) and the sky's slow clock its curtains drift on (clock2.x). */
	static void packAurora(MemorySegment look) {
		look.set(ValueLayout.JAVA_FLOAT_UNALIGNED, NIGHT + 8, aurora * user("auroraBrightness"));
		look.set(ValueLayout.JAVA_FLOAT_UNALIGNED, CLOCK2, (float) (((System.nanoTime() - startNanos) * 1e-9) % 65536.0));
	}

	/** The settings screen's gain NAME (mcopt.shade.user.NAME), live. */
	private static float user(String name) {
		return mcopt.metal.shade.ShadeSettings.user(name);
	}

	private static float smooth(float e0, float e1, float x) {
		float t = Math.min(Math.max((x - e0) / (e1 - e0), 0f), 1f);
		return t * t * (3f - 2f * t);
	}

	/** A palette colour authored as the screen shows it (sRGB) back through 1.20.1's tone curve, at E_REF (ShadeLook.ldrToHdr). */
	private static void putSky(float[] out, int hex, float gain) {
		float[] l = srgbLin(hex);
		for (int i = 0; i < 3; i++) {
			// shade_common.metal shadeCurve: t = y^2 1.006 / (y + 0.006), y = 1 - 2^(-1.5869637 x)
			double t = Math.min(l[i], 0.98), y = (t + Math.sqrt(t * t + 4 * 1.006 * 0.006 * t)) / (2 * 1.006);
			double x = -Math.log(1 - Math.min(y, 0.999)) / Math.log(2) / 1.5869637;
			out[i] = (float) (x * gain / E_REF);
		}
	}

	private static float[] srgbLin(int hex) {
		float[] c = {((hex >> 16) & 255) / 255f, ((hex >> 8) & 255) / 255f, (hex & 255) / 255f};
		for (int i = 0; i < 3; i++) c[i] = c[i] <= 0.04045f ? c[i] / 12.92f : (float) Math.pow((c[i] + 0.055f) / 1.055f, 2.4f);
		return c;
	}

	private static void addChroma(float[] acc, int hex, float w) {
		float[] c = srgbLin(hex);
		float l = Math.max(luma(c), 1e-6f);
		for (int i = 0; i < 3; i++) acc[i] += c[i] / l * w;
	}

	private static float luma(float[] c) {
		return 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
	}

	private static void setLuma(float[] c, float y) {
		float l = luma(c);
		if (l <= 0f) return;
		for (int i = 0; i < 3; i++) c[i] *= y / l;
	}

	private static void scale(float[] c, float s) {
		for (int i = 0; i < 3; i++) c[i] *= s;
	}

	private static void copy3(float[] src, float[] dst) {
		System.arraycopy(src, 0, dst, 0, 3);
	}

	private static void put4(MemorySegment b, int at, float x, float y, float z, float w) {
		b.set(ValueLayout.JAVA_FLOAT_UNALIGNED, at, x);
		b.set(ValueLayout.JAVA_FLOAT_UNALIGNED, at + 4, y);
		b.set(ValueLayout.JAVA_FLOAT_UNALIGNED, at + 8, z);
		b.set(ValueLayout.JAVA_FLOAT_UNALIGNED, at + 12, w);
	}
}
