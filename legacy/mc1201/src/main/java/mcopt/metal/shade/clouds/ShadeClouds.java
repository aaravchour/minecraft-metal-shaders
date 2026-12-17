/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */

package mcopt.metal.shade.clouds;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import mcopt.metal.shade.ShadeFrame;
import mcopt.metal.shade.ShadeLook;

/**
 * 1.20.1: the 26.x volumetric clouds' per-frame driver (the 26.x ShadeClouds.update without its game reads, Distant
 * Horizons, the blocky styles, the lean pipelines and the GPU timer): wind, the day's weather (CloudWeather), the history's
 * size, the checkerboard and dome schedule, CloudParams for the passes (mcclouds.m through Native) and the clouds'
 * ShadeLook fields for the sky and terrain. The volumetric style only.
 */
public final class ShadeClouds {
	/** mcclouds.m on 1.20.1 (mcopt.legacy.MetalGL). */
	public interface Native {
		/** The history, march and dome sizes; true if the targets were remade. */
		boolean size(int hw, int hh, int mw, int mh, int dw, int dh);

		/** This frame's passes: CloudParams (bytes at params) and mc_clouds_render's flags. */
		void render(long params, int bytes, int flags);
	}

	private static final CloudParams PARAMS = new CloudParams();
	private static final CloudWeather WEATHER = new CloudWeather();
	private static final MemorySegment PACKED = Arena.global().allocate(CloudParams.SIZE, 16);
	private static long lastNanos, lastTicks = Long.MIN_VALUE;
	private static int frame, domeFrames, domeSlice, lastChecker = -1, lastMode = -1;
	private static double lastX, lastY, lastZ;
	private static float lastBase = Float.NaN, lastThickness = -1f, lastCells = -1f, lastBillows = -1f;
	private static boolean wasActive, lastShadows, lastDome, lastRealistic = true;

	private ShadeClouds() {
	}

	/** The volumetric style only (CloudConfig, CloudParams). */
	static boolean blocky() {
		return false;
	}

	static float leanStyle() {
		return 0f;
	}

	/** -Dmcopt.shade.clouds (default true). */
	public static boolean enabled() {
		return CloudConfig.ENABLED;
	}

	/** The passes' MSL (mm_clouds_init). */
	public static String source() {
		return mcopt.metal.shade.ShadeMsl.prelude() + "\n" + mcopt.metal.shade.ShadeMsl.resource("clouds.metal");
	}

	/** The layer's base (absolute y) the clouds drew at last, NaN while they don't draw. */
	public static float base() {
		return wasActive ? PARAMS.base : Float.NaN;
	}

	/**
	 * This frame's clouds: f filled for this frame (LegacyFrame.cloudFrame), dayTicks the level's day time, vanillaHeight
	 * the dimension's cloud height, width x height the world target. look: this frame's ShadeLook (SIZE bytes), which gets
	 * the clouds' fields (zero while they don't draw). False: no clouds this frame.
	 */
	public static boolean update(ShadeFrame f, long dayTicks, float partialTick, float vanillaHeight, int width, int height, MemorySegment look,
		Native n) {
		ByteBuffer lb = look.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
		if (f == null) {
			wasActive = false;
			PARAMS.packLook(lb, false);
			return false;
		}
		long now = System.nanoTime();
		float dt = lastNanos == 0 ? 0f : Math.min((now - lastNanos) / 1e9f, 0.25f);
		boolean longGap = lastNanos != 0 && now - lastNanos > 1_000_000_000L;
		lastNanos = now;
		double dx = f.cameraX - lastX, dy = f.cameraY - lastY, dz = f.cameraZ - lastZ;
		boolean teleport = dx * dx + dy * dy + dz * dz > 64.0 * 64.0;
		boolean snap = !wasActive || longGap || teleport;
		if (lastTicks != Long.MIN_VALUE && Math.abs(dayTicks - lastTicks) > 200) snap = true; // /time set: the sky jumps
		lastTicks = dayTicks;
		lastX = f.cameraX;
		lastY = f.cameraY;
		lastZ = f.cameraZ;

		int dev = CloudConfig.devBits(), mode = CloudConfig.modeBits();
		boolean realistic = CloudConfig.realistic();
		boolean modeChanged = lastMode < 0 || ((mode ^ lastMode) & CloudConfig.MODE_STABLE) != 0 || realistic != lastRealistic;
		lastMode = mode;
		lastRealistic = realistic;
		float scale = (dev & CloudConfig.DEV_SCALE_ALT) != 0 ? CloudConfig.SCALE_ALT : CloudConfig.scale();
		int hw = Math.max(16, Math.round(width * scale)), hh = Math.max(16, Math.round(height * scale));
		int checker = (dev & CloudConfig.DEV_CHECKER_ALT) != 0 ? CloudConfig.CHECKER_ALT : CloudConfig.checker();
		if (checker != lastChecker) modeChanged = true;
		lastChecker = checker;
		hw = (hw + checker - 1) / checker * checker;
		hh = (hh + checker - 1) / checker * checker;
		int mw = hw / checker, mh = hh / checker;
		boolean resized = n.size(hw, hh, mw, mh, CloudConfig.DOME_W, CloudConfig.DOME_H);

		double days = (dayTicks + partialTick) / 24000.0;
		WEATHER.update(days, f.skyRain(), f.thunder, dt, snap, CloudConfig.SEED);
		float move = Boolean.getBoolean("mcopt.shade.clouds.freeze") ? 0f : dt;
		float sx = WEATHER.windX * WEATHER.windSpeed * move, sz = WEATHER.windZ * WEATHER.windSpeed * move;
		CloudParams p = PARAMS;
		p.windX = (p.windX + sx) % (CloudParams.WEATHER_PERIOD * 64);
		p.windZ = (p.windZ + sz) % (CloudParams.WEATHER_PERIOD * 64);
		p.wind3X = (p.wind3X + sx * CloudConfig.NOISE_DRIFT) % (CloudParams.NOISE_PERIOD * 64);
		p.wind3Z = (p.wind3Z + sz * CloudConfig.NOISE_DRIFT) % (CloudParams.NOISE_PERIOD * 64);
		p.cirrusX = (p.cirrusX + sx * 1.7) % (CloudParams.WEATHER_PERIOD * 64);
		p.cirrusZ = (p.cirrusZ + sz * 1.7) % (CloudParams.WEATHER_PERIOD * 64);
		p.windStepX = sx;
		p.windStepZ = sz;
		p.vanillaCells = false;
		float baseSet = CloudConfig.base(), thickness = CloudConfig.thickness();
		if (Float.compare(baseSet, lastBase) != 0 || thickness != lastThickness) modeChanged = true;
		lastBase = baseSet;
		lastThickness = thickness;
		float cellK = CloudConfig.cellScale(), billowK = CloudConfig.billowScale();
		if (cellK != lastCells || billowK != lastBillows) modeChanged = true;
		lastCells = cellK;
		lastBillows = billowK;
		p.base = Float.isNaN(baseSet) ? (Float.isFinite(vanillaHeight) && vanillaHeight > 0f ? vanillaHeight + 8f : 200f) : baseSet;
		p.top = p.base + thickness;
		p.histW = hw;
		p.histH = hh;
		p.marchW = mw;
		p.marchH = mh;
		p.checker = checker;
		p.frame = frame++;
		boolean domeOn = CloudConfig.dome();
		if (domeOn && !lastDome) modeChanged = true;
		lastDome = domeOn;
		p.reset = snap || resized || modeChanged;
		if (p.reset) {
			domeFrames = 0;
			domeSlice = 0;
		}
		p.domeValid = domeOn && domeFrames > 0;
		p.domeUpdates = domeFrames;
		p.opacity = CloudConfig.userOpacity();
		p.dev = dev;
		p.mode = mode;
		int domeEvery = (dev & CloudConfig.DEV_OLD_DOME) != 0 ? 4 : CloudConfig.DOME_EVERY;
		int domeStep = Math.max(1, domeEvery / 4);
		boolean domeFull = domeOn && p.reset;
		boolean domeSliced = domeOn && !p.reset && (domeStep == 1 || (p.frame % domeStep) == 1);
		boolean shadows = CloudConfig.shadows();
		float shadowStr = shadows ? CloudConfig.shadowStrength() * CloudParams.smoothstep(0.04f, 0.18f, f.sky.lightDir[1]) * p.opacity : 0f;
		p.shadowUpdate = shadows && shadowStr > 0.001f && ((p.frame & 7) == 7 || p.reset || !lastShadows);
		lastShadows = shadows;
		ByteBuffer packed = PACKED.asByteBuffer().order(ByteOrder.LITTLE_ENDIAN);
		p.pack(packed, f, WEATHER);
		int flags = 2 | (p.shadowUpdate ? 1 : 0) | (domeFull ? 4 : domeSliced ? (4 | 128) : 0)
			| ((mode & CloudConfig.MODE_STABLE) != 0 ? 16 : 0) | (p.looks << 8);
		n.render(PACKED.address(), CloudParams.SIZE, flags);
		if ((flags & 4) != 0) {
			if ((flags & 128) != 0) {
				if (++domeSlice >= 4) {
					domeSlice = 0;
					domeFrames++;
				}
			} else {
				domeSlice = 0;
				domeFrames++;
			}
		}
		wasActive = true;
		// the consumers' view of the history: this frame's view-projection without jitter (shadeCloudsScreen)
		f.viewProj.get(ShadeLook.VIEW_PROJ, lb);
		p.packLook(lb, true);
		return true;
	}
}
