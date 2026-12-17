/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */

package mcopt.metal.shade.vl;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import mcopt.metal.shade.ShadeFrame;
import mcopt.metal.shade.ShadeSky;
import org.joml.Vector4f;

/**
 * 1.20.1: the 26.x volumetric light (light shafts, crepuscular rays, the canopy mist) on M1's LDR path: the 26.x ShadeVl's
 * per-frame flow and VlParams packing with the HDR art layer (ShadeLook), the air mode and the fold left out, as 26.x runs
 * them without M2. mcvl.m's passes march the sun's shadow map and add the light onto the world's RGBA8 target before the
 * hand (vl_composite, through M1's tone curve).
 */
public final class ShadeVl {
	/** mcvl.m on 1.20.1 (mcopt.legacy.MetalGL). */
	public interface Native {
		/** mc_vl_render's flags and sizes; 0, else an error. */
		int render(long params, int bytes, int vw, int vh, int lw, int lh, int flags);
	}

	private static final int PARAM_BYTES = 528; // VlParams (vl.metal), 33 x float4
	private static final MemorySegment PARAMS_MEM = Arena.global().allocate(PARAM_BYTES, 16);
	private static final ByteBuffer PARAMS = PARAMS_MEM.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
	private static final Vector4f SCRATCH_CLIP = new Vector4f();
	private static final float SEA = 63f;
	private static long lastNanos;
	private static int frame, allocW, allocH, prevLiveW, prevLiveH;
	private static double prevX, prevY, prevZ;
	private static boolean hasPrevious, lastUnderwater, resetCanopy = true, failed;
	private static float humidity = -1f;

	private ShadeVl() {
	}

	/** -Dmcopt.shade.vl (default true). */
	public static boolean enabled() {
		return VlConfig.ENABLED;
	}

	/** The passes' MSL (mm_vl_init). */
	public static String source() {
		return mcopt.metal.shade.ShadeMsl.prelude() + "\n" + mcopt.metal.shade.ShadeMsl.resource("vl.metal");
	}

	public static String describe() {
		return VlConfig.describe();
	}

	/** A biome's humidity from its temperature and precipitation (the 26.x ShadeVl.biomeHumidity). */
	public static float biomeHumidity(float temperature, boolean precipitation) {
		return !precipitation ? 0.1f : temperature >= 0.9f ? 0.95f : temperature >= 0.75f ? 0.75f : temperature < 0.2f ? 0.45f : 0.6f;
	}

	/** Called when the level changes or the shafts are skipped for a frame: the history starts over next time. */
	public static void reset() {
		hasPrevious = false;
	}

	/**
	 * One frame of light shafts: f this frame's (LegacyFrame.cloudFrame), humidityTarget the biome's at the eye,
	 * waterSurface the water's top above an eye under water (absolute y, NaN if none), width x height the world target.
	 * False when nothing was drawn.
	 */
	public static boolean render(ShadeFrame f, float humidityTarget, double waterSurface, int width, int height, Native n) {
		if (failed) return false;
		if (f.underwater && !VlConfig.underwater()) {
			hasPrevious = false;
			return false;
		}
		long now = System.nanoTime();
		float dt = lastNanos == 0 ? 0f : Math.min((now - lastNanos) / 1e9f, 1f);
		lastNanos = now;
		boolean reset = !hasPrevious || !VlConfig.TEMPORAL || f.underwater != lastUnderwater;
		lastUnderwater = f.underwater;
		double dx = f.cameraX - prevX, dy = f.cameraY - prevY, dz = f.cameraZ - prevZ;
		if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) > 8) reset = true;
		if (reset) dx = dy = dz = 0;
		prevX = f.cameraX;
		prevY = f.cameraY;
		prevZ = f.cameraZ;
		if (!hasPrevious) resetCanopy = true;
		hasPrevious = true;

		float minRows = mcopt.metal.shade.ShadeHost.get().tier() == 0 ? 360f : 540f;
		float vlScale = VlConfig.scaleLive(VlConfig.ft21() ? VlConfig.SCALE : Math.max(VlConfig.SCALE, Math.min(0.5f, minRows / Math.max(height, 1))));
		int vw = Math.max(1, Math.round(width * vlScale)), vh = Math.max(1, Math.round(height * vlScale));
		int lw = vw, lh = vh;
		if (vw != allocW || vh != allocH || reset) {
			allocW = vw;
			allocH = vh;
			prevLiveW = lw;
			prevLiveH = lh;
		}
		humidity = humidity < 0f ? humidityTarget : mix(humidity, humidityTarget, 1f - (float) Math.exp(-dt / 6f));
		if (!pack(f, waterSurface, width, height, lw, lh, (float) prevLiveW / vw, (float) prevLiveH / vh, dx, dy, dz, dt, reset)) {
			hasPrevious = false; // nothing to draw (deep in a cave, no light): no passes at all
			return false;
		}
		int flags = (VlConfig.CANOPY < 0 ? 1 : 0) | (reset ? 2 : 0);
		int r = n.render(PARAMS_MEM.address(), PARAM_BYTES, vw, vh, lw, lh, flags);
		if (r != 0) {
			failed = true;
			return false;
		}
		prevLiveW = lw;
		prevLiveH = lh;
		resetCanopy = false;
		frame++;
		return true;
	}

	/** The 26.x ShadeVl.pack with look == null (M1): no art layer, no air mode, no fold. */
	private static boolean pack(ShadeFrame f, double waterSurface, int width, int height, int vw, int vh, float histU, float histV, double dx, double dy,
		double dz, float dt, boolean reset) {
		ByteBuffer b = PARAMS;
		float sunY = f.sunDir.y;
		boolean sunLight = f.sky.sunLight;
		boolean morning = f.dayTime > 0.5f;
		float rain = f.skyRain();
		float fogRain = f.rainFogAmount();
		float hum = humidity;
		float golden = sunLight ? 1f - smoothstep(0.05f, 0.55f, sunY) : 0f;
		float day = smoothstep(-0.05f, 0.25f, sunY);

		float mistLow = morning ? 0.0105f : 0.0065f;
		float mist = sunLight ? mix(0.0016f, mistLow, golden) : 0.0045f;
		float haze = 0.00085f * (1f + 0.6f * golden) * (sunLight ? 1f : 1.3f);
		float mistBase = SEA + 2f, mistH = 12f, hazeBase = SEA + 16f, hazeH = 48f;
		mist *= 0.6f + 0.8f * hum;
		mist *= 1f + 3f * fogRain;
		haze *= 1f + 2f * fogRain;
		float canopyMist = (sunLight ? mix(0.008f, 0.03f, golden) : 0.01f) * (0.7f + 0.6f * hum) * (1f + fogRain) * VlConfig.mist() * eyeLight(f)
			* VlConfig.live("mcopt.shade.vl.mistGain", 1f);
		float[] amb = f.sky.ambientSky;
		float ambK = 0.2f * (f.underwater ? 0f : eyeLight(f));
		float camY = (float) f.cameraY;

		float eye = eyeLight(f);
		float lightUp = smoothstep(0.0f, 0.08f, sunLight ? sunY : f.moonDir.y);
		float strength = VlConfig.strength() * (1f - 0.6f * rain) * (f.underwater ? waterLight(f) : eye) * lightUp * (sunLight ? 1f : 2.0f * VlConfig.moon());
		float userWater = f.underwater ? VlConfig.userUnderwater() : 1f;
		strength *= userWater;
		strength *= VlConfig.look("mcopt.shade.vl.gain", 1f, 1f);

		float[] c = f.sky.light;
		float lum = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
		float sat = 1f + 0.55f * golden * day;
		float airEnd = VlConfig.dist();
		float lr = Math.max(lum + (c[0] - lum) * sat, 0f), lg = Math.max(lum + (c[1] - lum) * sat, 0f), lb = Math.max(lum + (c[2] - lum) * sat, 0f);
		float g = VlConfig.live("mcopt.shade.vl.g", VlConfig.ft21() ? (sunLight ? mix(0.5f, 0.72f, golden) : 0.6f) : (sunLight ? 0.78f : 0.7f));

		float[] l = f.sky.lightDir;
		Vector4f clip = f.viewProj.transform(SCRATCH_CLIP.set(l[0], l[1], l[2], 0f));
		float onScreen = 0f, sx = 0f, sy = 0f;
		if (clip.w > 1e-4f && VlConfig.SS_TAPS > 0 && !f.underwater) {
			float nx = clip.x / clip.w, ny = clip.y / clip.w;
			onScreen = 1f - smoothstep(1.05f, 1.9f, Math.max(Math.abs(nx), Math.abs(ny)));
			sx = (nx * 0.5f + 0.5f) * width;
			sy = (ny * 0.5f + 0.5f) * height;
		}
		onScreen *= smoothstep(-0.02f, 0.08f, l[1]) * eye;
		float surfaceRel = Double.isNaN(waterSurface) ? 4f : (float) (waterSurface - f.cameraY);
		float canopyUp = 1f - (float) Math.exp(-dt / 1.5f), canopyDown = 1f - (float) Math.exp(-dt / 4f);
		// the settings screen's god rays (mcopt.shade.user.godrays, percent; 0 = none: no passes), live
		float userRays = godrays();

		b.clear();
		put(b, vw, vh, width, height);
		put(b, strength, airEnd, VlConfig.live("mcopt.shade.vl.stepsLive", VlConfig.STEPS), g);
		put(b, haze, mist, mistBase - camY, mistH);
		put(b, hazeBase - camY, hazeH, VlConfig.look("mcopt.shade.vl.iso", 0.12f, 0.35f), 0.05f);
		put(b, lr, lg, lb, canopyMist);
		put(b, VlConfig.SS_TAPS > 0 ? (0.12f + 0.2f * golden) * VlConfig.live("mcopt.shade.vl.crepGain", 1f) * userRays : 0f,
			VlConfig.SS_TAPS > 0 ? VlConfig.live("mcopt.shade.vl.crepTaps", VlConfig.SS_TAPS) : 0f, onScreen, VlConfig.live("mcopt.shade.vl.crepFall", 6f));
		put(b, sx, sy, VlConfig.TEMPORAL ? VlConfig.STILL : 0f, (VlConfig.BOX3 ? 1 : 0) + (VlConfig.HIST_DEPTH ? 2 : 0)
			+ (VlConfig.CREP_SMOOTH ? 4 : 0) + (VlConfig.NEAR_DITHER ? 8 : 0) + (VlConfig.WATER_DITHER ? 16 : 0)
			+ (VlConfig.look("mcopt.shade.vl.marchDither", 1f, 0f) > 0.5f ? 32 : 0)
			+ (VlConfig.look("mcopt.shade.vl.farShadow", 1f, 0f) > 0.5f ? 64 : 0));
		put(b, 0.4f, 0.11f, 0.06f, 0.022f);
		put(b, surfaceRel, f.underwater ? 1f : 0f, 48f, 1f);
		put(b, VlConfig.TEMPORAL ? (VlConfig.WATER_M3 && f.underwater ? 0.8f : 0.9f) : 0f, reset ? 1f : 0f, frame & 1023, VlConfig.WATER_M3 ? f.waterTime : f.gameTimeSeconds);
		put(b, (float) dx, (float) dy, (float) dz, canopyUp);
		put(b, 0.7f * VlConfig.look("mcopt.shade.vl.openGain", 1f, 1f), 1.6f * VlConfig.look("mcopt.shade.vl.canopyGain", 2.5f, 1f), VlConfig.CANOPY, VlConfig.DEBUG);
		put(b, resetCanopy ? 1f : 0f, VlConfig.look("mcopt.shade.vl.mistTopH", 16f, 8f), canopyDown, VlConfig.look("mcopt.shade.vl.nearStepsLive", 2f * VlConfig.NEAR_STEPS, VlConfig.NEAR_STEPS));
		put(b, VlConfig.look("mcopt.shade.vl.mistRange", 24f, 16f), VlConfig.look("mcopt.shade.vl.mistTop", 16f, 4f), VlConfig.extinction() ? 1f : 0f, 0.5f);
		float sunK = 0.25f * ambK;
		float openCut = 0.5f, carve = 0f;
		put(b, amb[0] * ambK + lr * sunK, amb[1] * ambK + lg * sunK, amb[2] * ambK + lb * sunK, openCut);
		put(b, carve, 0f, histU, histV);
		float sunsetArt = ShadeSky.sunsetArt ? golden : 0f;
		put(b, VlConfig.skyRays(), (VlConfig.sunsetRays() - 1f) * sunsetArt, VlConfig.sunsetFar() ? 1f : 0f, VlConfig.sunsetFall());
		put(b, VlConfig.live("mcopt.shade.vl.canopyMin", 0f), openCut, carve, 0f);
		put(b, VlConfig.live("mcopt.shade.vl.farGain", 1f), VlConfig.live("mcopt.shade.vl.farCut", 0.5f), VlConfig.look("mcopt.shade.vl.soft", 0.15f, 0f),
			VlConfig.live("mcopt.shade.vl.radialStep", 2f));
		put(b, VlConfig.look("mcopt.shade.vl.hpKeep", 0.2f, 1f), VlConfig.look("mcopt.shade.vl.hpGain", 1.8f, 1f), VlConfig.live("mcopt.shade.vl.hpRadius", 2f), 0f);
		float vm = Math.max(Math.max(Math.abs(clip.x), Math.abs(clip.y)), Math.max(Math.abs(clip.w), 1e-6f));
		put(b, clip.x / vm, clip.y / vm, clip.w / vm, 0f);
		put(b, VlConfig.look("mcopt.shade.vl.crepGeo", 0f, 1f), VlConfig.live("mcopt.shade.vl.airGridUp", 16f), VlConfig.live("mcopt.shade.vl.airGateLo", 0.6f),
			VlConfig.live("mcopt.shade.vl.airGateHi", 0.95f));
		// the air mode's blocks (air .. air9): off on M1
		float airSteps = VlConfig.live("mcopt.shade.vl.airSteps", VlConfig.STEPS + VlConfig.NEAR_STEPS);
		if (!sunLight) airSteps = Math.min(airSteps, 14f);
		put(b, 0f, VlConfig.live("mcopt.shade.vl.airMin", 8f), VlConfig.live("mcopt.shade.vl.airGrowth", 0.1f), airSteps);
		put(b, airEnd, VlConfig.live("mcopt.shade.vl.airSkyCut", 0f), VlConfig.live("mcopt.shade.vl.airShadow", 1f), VlConfig.live("mcopt.shade.vl.airForestGain", 0.8f));
		put(b, 0f, 0f, 0f, 2f);
		put(b, 0f, 0f, 0f, 4f);
		put(b, 0.3f, 0.85f, 6f, 0.05f);
		put(b, 0f, 0.45f, 0.2f, -1f);
		put(b, 0f, 0f, 0.4f, 0f);
		put(b, 1f, 5f, 0f, 1f);
		put(b, 1.5f, 12f, 0f, VlConfig.live("mcopt.shade.vl.crepReproj", 1f));
		put(b, 0f, 0f, 0f, Math.max(0f, Math.min(1f, VlConfig.live("mcopt.shade.vl.spatial", 0.3f))));
		put(b, 0.2f, 0f, 0f, 0f);
		if (userRays <= 0f || userWater <= 0f) return false;
		return strength > 1e-3f || canopyMist > 1e-6f || f.underwater;
	}

	private static float godrays() {
		String v = System.getProperty("mcopt.shade.user.godrays");
		if (v == null) return 1f;
		try {
			return Math.max(0f, Math.min(2f, Float.parseFloat(v.trim()) / 100f));
		} catch (NumberFormatException e) {
			return 1f;
		}
	}

	private static float eyeLight(ShadeFrame f) {
		return smoothstep(2.5f / 15f, 9.5f / 15f, f.eyeSkyLight / 15f);
	}

	private static float waterLight(ShadeFrame f) {
		return smoothstep(2.5f / 15f, 9.5f / 15f, Math.max(f.eyeSkyLight, f.waterSkyLight) / 15f);
	}

	private static void put(ByteBuffer b, float x, float y, float z, float w) {
		b.putFloat(x).putFloat(y).putFloat(z).putFloat(w);
	}

	private static float smoothstep(float a, float b, float x) {
		float t = Math.max(0f, Math.min(1f, (x - a) / (b - a)));
		return t * t * (3f - 2f * t);
	}

	private static float mix(float a, float b, float t) {
		return a + (b - a) * t;
	}
}
