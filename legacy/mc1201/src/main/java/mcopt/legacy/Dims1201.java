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
 * kind. 1.20.1 has no End flash (its light stays off) and no settings screen yet (every player gain 1). Render thread only.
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
	private static final int NIGHT = 672, CLOCK2 = 704, DIM_TINT = 752, FLASH = 768;

	private static final float[] netherW = {1f, 0f, 0f, 0f, 0f};
	private static int lastDim = -1;
	private static float fogEnd = 96f, fogDensity, bossFogWeight;
	private static boolean bossFog;
	private static long lastNanos, startNanos;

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
		setLuma(amb, NETHER_AMBIENT / E_REF);
		float[] up = amb.clone();
		scale(up, 0.85f); // the ceiling's light from above a little dimmer; lava fills from below (shader)
		copy3(up, s.ambientSky);
		copy3(amb, s.ambientGround);
		copy3(amb, s.ambientToward);
		copy3(amb, s.ambientAway);
		Arrays.fill(s.light, 0f);
		s.sunLight = false;
		setLuma(fog, fogLuma * NETHER_FOG_GAIN / E_REF);
		copy3(fog, s.horizon[0]);
		float[] lavaC = {1.0f, 0.27f, 0.05f};
		setLuma(lavaC, NETHER_LAVA_UP / E_REF * lava);
		copy3(lavaC, s.horizon[1]);
		setLuma(acc, fogLuma * NETHER_FOG_GAIN / E_REF);
		copy3(acc, s.horizon[2]);
		fogDensity = NETHER_SIGMA / Math.max(fogEnd, 16f) * density;
		bossFog = false;
	}

	private static void end(ShadeSky.Result s, float dt) {
		float[] key = srgbLin(0xC7B8FF);
		float keyY = Math.max(luma(key), 1e-6f);
		for (int c = 0; c < 3; c++) key[c] = 0.30f * key[c] / keyY + 0.70f;
		scale(key, END_KEY / E_REF);
		copy3(key, s.light);
		s.sunLight = true;
		System.arraycopy(END_LIGHT, 0, s.lightDir, 0, 3);
		float[] amb = srgbLin(0xB4A1E0);
		float ambientY = END_AMBIENT / E_REF;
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
		putSky(s.horizon[2], 0x07050F, 1f);
		putSky(s.horizon[3], 0x1C1230, 1f);
		putSky(s.horizon[4], 0x9A6AFF, 1f);
		putSky(s.horizon[5], 0x6AE0FF, 1f);
		putSky(s.horizon[6], 0x6A3FA0, 0.7f); // the nebula a little fainter
		putSky(s.horizon[7], 0x2F7F8F, 0.6f);
		bossFog = Minecraft.getInstance().gui.getBossOverlay().shouldCreateWorldFog();
		bossFogWeight += ((bossFog ? 1f : 0f) - bossFogWeight) * (1f - (float) Math.exp(-dt / 1.5f));
		fogDensity = END_FOG_SIGMA * (1f + 0.5f * bossFogWeight);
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
		look.set(ValueLayout.JAVA_FLOAT_UNALIGNED, CLOCK2, (float) (((System.nanoTime() - startNanos) * 1e-9) % 65536.0));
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
