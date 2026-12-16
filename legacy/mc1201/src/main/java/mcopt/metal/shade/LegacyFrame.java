/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package mcopt.metal.shade;

import java.lang.foreign.MemorySegment;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED;

/**
 * 1.20.1: struct ShadeFrame (the 26.x shade_common.metal, 1024 bytes) as the 26.x M1 shading fills it: the camera, the sun and
 * moon, the atmosphere's light from the shared ShadeSky model, fog and an eye-adapted exposure. Offsets as in the 26.x
 * ShadeFrame.java (no game types here; mcopt.legacy.Shade1201 reads the game). In this package for ShadeSky.Sky's
 * package-private accessors. Fields the 1.20.1 port doesn't drive yet (TAA, weather lines, dev bits) stay at the
 * values meaning "off".
 */
public final class LegacyFrame {
	public static final int SIZE = 1024;
	private static final int VIEW = 0, PROJ = 64, VIEW_PROJ = 128, INV_VIEW_PROJ = 192, PREV_VIEW_PROJ = 256, SHADOW_VIEW_PROJ = 320,
		CAMERA_BLOCK = 448, CAMERA_FRACT = 464, SUN_DIR_WORLD = 480, SUN_DIR_VIEW = 496, MOON_DIR_WORLD = 512, LIGHT_DIR_WORLD = 528,
		SUN_COLOR = 544, AMBIENT_SKY = 560, AMBIENT_GROUND = 576, AMBIENT_BLOCK = 592, FOG_COLOR = 608, FOG_RANGE = 624, FOG_SKY = 640,
		SKY_COLOR = 656, ZENITH_COLOR = 672, HORIZON = 688, CASCADE_SPLITS = 816, SHADOW_PARAMS = 832, SCREEN = 848, TIME = 864,
		WEATHER = 880, ATMOSPHERE = 912, AMBIENT_TOWARD = 928, AMBIENT_AWAY = 944, FLAGS = 960, FLAGS2 = 976, SUN_PATH = 992,
		WX_LINE = 1008;
	public static final int DIM_OVERWORLD = 0, DIM_NETHER = 1, DIM_END = 2, DIM_VANILLA = 3;
	public static final int FOG_AIR = 0, FOG_WATER = 1, FOG_LAVA = 2, FOG_POWDER_SNOW = 3;
	/** The phases' moonlight, full to new (the 26.x ShadeFrameUpdater's). */
	private static final float[] MOON_BRIGHTNESS = {1f, 0.75f, 0.5f, 0.25f, 0f, 0.25f, 0.5f, 0.75f};
	/** Torches: warm amber (the 26.x ShadeFrame.blockLight). */
	private static final float[] BLOCK_LIGHT = {3.8f, 1.62f, 0.38f};
	private static final float MIN_AMBIENT = 0.004f;

	// ---- inputs, set by the caller each frame (camera-relative world space) ----
	public final Matrix4f view = new Matrix4f(), proj = new Matrix4f();
	public double cameraX, cameraY, cameraZ;
	public double sunAngle;
	public int moonPhase;
	public float rain, thunder, nightVision, starBrightness, partialTick, gameTimeSeconds;
	public int width = 1, height = 1, dimension = DIM_OVERWORLD, fogType = FOG_AIR, eyeSkyLight = 15, frameIndex;
	/** The game's fog colour (sRGB) and how much it replaces the atmosphere (1 under water, in lava, with blindness). */
	public final float[] fogColor = new float[4];
	public float fogStart, fogEnd = 1e6f, skyColorR = 0.5f, skyColorG = 0.7f, skyColorB = 1f;
	/** The sun's shadow map (mcopt.metal.shade.shadow.Shadow1201): on, its two cascades (camera-relative world to light clip,
	 * column-major) and its texel sizes in blocks. */
	public boolean shadows;
	/** Outside the overworld (mcopt.legacy.Dims1201): the fixed exposure its palettes are authored for; 0 = eye adaptation. */
	public float exposureOverride;
	public final float[] shadowMatrices = new float[32];
	public float shadowTexelUv = 1f / 2048f, shadowTexel0 = 1f / 32f, shadowTexel1 = 1f / 8f, shadowNear = 32f, shadowFar = 128f;

	// ---- derived ----
	private final Matrix4f viewProj = new Matrix4f(), invViewProj = new Matrix4f(), prevViewProj = new Matrix4f();
	private final Matrix4f reversed = new Matrix4f(), identity = new Matrix4f();
	private final Vector3f sunDir = new Vector3f(), moonDir = new Vector3f(), scratch = new Vector3f();
	private final ShadeSky.Result sky = new ShadeSky.Result();
	private final double[] dir = new double[3];
	private final float[] matrix = new float[16];
	private float exposure, sunIntensity, moonIntensity, mie, phase;
	private double lastCameraX, lastCameraY, lastCameraZ, prevCameraX, prevCameraY, prevCameraZ;
	private boolean hasLast;
	private long lastNanos;

	/** Recomputes the sun, the atmosphere and the exposure (adapting over ShadeSky.ADAPT_SECONDS); then lightDir is this
	 * frame's and pack writes it all. */
	public void prepare() {
		long now = System.nanoTime();
		boolean snap = this.lastNanos == 0;
		float dt = snap ? 0f : Math.min((now - this.lastNanos) * 1e-9f, 1f);
		this.lastNanos = now;

		if (this.dimension == DIM_OVERWORLD) {
			ShadeSky.celestial(this.sunAngle, this.dir);
			this.sunDir.set((float) this.dir[0], (float) this.dir[1], (float) this.dir[2]);
			ShadeSky.celestial(this.sunAngle + Math.PI, this.dir);
			this.moonDir.set((float) this.dir[0], (float) this.dir[1], (float) this.dir[2]);
		} else {
			this.sunDir.set(0f, 1f, 0f);
			this.moonDir.set(0f, -1f, 0f);
		}
		float phase = MOON_BRIGHTNESS[Math.floorMod(this.moonPhase, 8)];
		ShadeSky.Sky s = new ShadeSky.Sky(this.sunDir.x, this.sunDir.y, this.sunDir.z, this.moonDir.x, this.moonDir.y, this.moonDir.z, phase,
			this.rain, this.thunder);
		ShadeSky.compute(s, this.sky);
		this.sunIntensity = s.sunIntensity();
		this.moonIntensity = s.moonIntensity();
		this.mie = s.mie();
		adapt(s, dt, snap);

		// GL projection (z in [-1, 1], near -1) -> the 26.x clip space (reversed z in [0, 1], near 1): z' = (w - z) / 2
		this.prevCameraX = this.hasLast ? this.lastCameraX : this.cameraX;
		this.prevCameraY = this.hasLast ? this.lastCameraY : this.cameraY;
		this.prevCameraZ = this.hasLast ? this.lastCameraZ : this.cameraZ;
		this.lastCameraX = this.cameraX;
		this.lastCameraY = this.cameraY;
		this.lastCameraZ = this.cameraZ;
		this.hasLast = true;
		this.reversed.identity().m22(-0.5f).m32(0.5f).mul(this.proj);
		this.prevViewProj.set(this.viewProj);
		this.reversed.mul(this.view, this.viewProj);
		this.viewProj.invert(this.invViewProj);
		this.phase = phase;
	}

	/**
	 * The 26.x ShadeFrame fields the shared cloud code reads (mcopt.metal.shade.clouds.CloudParams), from the frame prepared
	 * last: last frame's view-projection re-based on this frame's camera, as the 26.x one is.
	 */
	public void cloudFrame(ShadeFrame f) {
		f.proj.set(this.reversed);
		f.viewProj.set(this.viewProj);
		f.prevViewProj.set(this.prevViewProj).translate((float) (this.cameraX - this.prevCameraX), (float) (this.cameraY - this.prevCameraY),
			(float) (this.cameraZ - this.prevCameraZ));
		f.sunDir.set(this.sunDir);
		f.moonDir.set(this.moonDir);
		f.sky = this.sky;
		f.cameraX = this.cameraX;
		f.cameraY = this.cameraY;
		f.cameraZ = this.cameraZ;
		f.mie = this.mie;
		f.rain = this.rain;
		f.thunder = this.thunder;
		// the 26.x dayTime: 0 at noon (sunAngle 0), a quarter turn per quarter day
		f.dayTime = (float) (((this.sunAngle / (2.0 * Math.PI)) % 1.0 + 1.0) % 1.0);
		f.gameTimeSeconds = this.gameTimeSeconds;
		f.waterTime = this.gameTimeSeconds;
		f.eyeSkyLight = this.eyeSkyLight;
		f.waterSkyLight = this.eyeSkyLight;
		f.underwater = this.fogType == FOG_WATER;
	}

	/** The sun's elevation (sin) as prepare computed it. */
	public float sunY() {
		return this.sunDir.y;
	}

	/** The sky, light and ambient prepare computed: Dims1201 replaces them in the Nether and the End before pack. */
	public ShadeSky.Result sky() {
		return this.sky;
	}

	/** Unit world direction toward the light that shades and shadows this frame: the sun, or the moon at night. */
	public float[] lightDir() {
		return this.sky.lightDir;
	}

	/** Writes the frame prepared last (struct ShadeFrame) into out. */
	public void pack(MemorySegment out) {
		pack(out, this.phase);
	}

	/** The 26.x ShadeFrame.updateAtmosphere's eye adaptation, without the art layer's lifts (Natural lighting, cave grade). */
	private void adapt(ShadeSky.Sky s, float dt, boolean snap) {
		float eye = this.eyeSkyLight / 15f;
		float eyeCurve = eye / (4f - 3f * eye);
		float scene = this.sky.sceneLuma * eyeCurve + 0.05f * (1f - eyeCurve) + MIN_AMBIENT;
		float target = ShadeSky.KEY / (float) Math.pow(Math.max(scene, 1e-4f), ShadeSky.ADAPTATION);
		target *= 1f + 1.5f * this.nightVision;
		target *= 1f - 0.3f * this.rain * eyeCurve;
		target *= 1f + (s.exposureBias() - 1f) * eyeCurve;
		target = Math.min(Math.max(target, ShadeSky.EXPOSURE_MIN), ShadeSky.EXPOSURE_MAX * (1f + this.nightVision));
		if (snap || !(this.exposure > 0f)) {
			this.exposure = target;
		} else {
			float k = 1f - (float) Math.exp(-dt / ShadeSky.ADAPT_SECONDS);
			this.exposure = (float) Math.exp(Math.log(this.exposure) + (Math.log(target) - Math.log(this.exposure)) * k);
		}
	}

	private void pack(MemorySegment b, float phase) {
		b.fill((byte) 0);
		mat(b, VIEW, this.view);
		mat(b, PROJ, this.reversed);
		mat(b, VIEW_PROJ, this.viewProj);
		mat(b, INV_VIEW_PROJ, this.invViewProj);
		mat(b, PREV_VIEW_PROJ, this.prevViewProj);
		if (this.shadows) {
			for (int i = 0; i < 32; i++) b.set(JAVA_FLOAT_UNALIGNED, SHADOW_VIEW_PROJ + 4L * i, this.shadowMatrices[i]);
		} else {
			mat(b, SHADOW_VIEW_PROJ, this.identity);
			mat(b, SHADOW_VIEW_PROJ + 64, this.identity);
		}
		double bx = Math.floor(this.cameraX), by = Math.floor(this.cameraY), bz = Math.floor(this.cameraZ);
		put4(b, CAMERA_BLOCK, (float) bx, (float) by, (float) bz, 1f);
		put4(b, CAMERA_FRACT, (float) (this.cameraX - bx), (float) (this.cameraY - by), (float) (this.cameraZ - bz), (float) (this.cameraY - 63));
		put4(b, SUN_DIR_WORLD, this.sunDir.x, this.sunDir.y, this.sunDir.z, this.sunDir.y);
		Vector3f sv = this.view.transformDirection(this.scratch.set(this.sunDir));
		put4(b, SUN_DIR_VIEW, sv.x, sv.y, sv.z, 0f);
		put4(b, MOON_DIR_WORLD, this.moonDir.x, this.moonDir.y, this.moonDir.z, phase);
		float[] l = this.sky.lightDir;
		put4(b, LIGHT_DIR_WORLD, l[0], l[1], l[2], this.sky.sunLight ? 1 : 0);
		float[] c = this.sky.light;
		put4(b, SUN_COLOR, c[0], c[1], c[2], ShadeSky.luma(c[0], c[1], c[2]));
		put3(b, AMBIENT_SKY, this.sky.ambientSky, 0f);
		put3(b, AMBIENT_GROUND, this.sky.ambientGround, 0f);
		put3(b, AMBIENT_BLOCK, BLOCK_LIGHT, MIN_AMBIENT + 0.04f * this.nightVision);
		put4(b, FOG_COLOR, this.fogColor[0], this.fogColor[1], this.fogColor[2], this.fogColor[3]);
		put4(b, FOG_RANGE, this.fogStart, this.fogEnd, this.fogStart, this.fogEnd);
		float rainFog = this.rain * 0.6f;
		put4(b, FOG_SKY, this.fogEnd, this.fogEnd, 0.0008f * (1f + 8f * rainFog), Math.min(0.5f + 0.4f * rainFog, 1f));
		put4(b, SKY_COLOR, this.skyColorR, this.skyColorG, this.skyColorB, 1f - this.rain);
		put3(b, ZENITH_COLOR, this.sky.zenith, 1f);
		for (int i = 0; i < 8; i++) put3(b, HORIZON + 16 * i, this.sky.horizon[i], 0f);
		// ShadowPass.splits: the distance each cascade covers inside its blend band (near pushed 40% ahead, far lagging an eighth)
		put4(b, CASCADE_SPLITS, (0.85f - 0.4f) * this.shadowNear, (0.85f - 0.125f) * this.shadowFar, this.shadowTexel0, this.shadowTexel1);
		put4(b, SHADOW_PARAMS, this.shadowTexelUv, 1f / this.shadowTexelUv, 0f, 1.5f);
		put4(b, SCREEN, this.width, this.height, 1f / this.width, 1f / this.height);
		float dayTime = (float) (this.sunAngle / (2 * Math.PI) - Math.floor(this.sunAngle / (2 * Math.PI)));
		put4(b, TIME, dayTime, this.gameTimeSeconds, this.exposureOverride > 0f ? this.exposureOverride : this.exposure, this.partialTick);
		put4(b, WEATHER, this.rain, this.thunder, this.nightVision, this.starBrightness);
		put4(b, ATMOSPHERE, this.sunIntensity, this.moonIntensity, this.mie, ShadeSky.SKY_BRIGHTNESS);
		put3(b, AMBIENT_TOWARD, this.sky.ambientToward, 0f);
		put3(b, AMBIENT_AWAY, this.sky.ambientAway, 0f);
		b.set(JAVA_INT_UNALIGNED, FLAGS, this.dimension);
		b.set(JAVA_INT_UNALIGNED, FLAGS + 4, this.fogType);
		b.set(JAVA_INT_UNALIGNED, FLAGS + 8, this.shadows ? 1 : 0);
		b.set(JAVA_INT_UNALIGNED, FLAGS2, this.frameIndex);
		b.set(JAVA_INT_UNALIGNED, FLAGS2 + 4, this.fogType == FOG_WATER ? 1 : 0);
		b.set(JAVA_INT_UNALIGNED, FLAGS2 + 8, 2);
		b.set(JAVA_INT_UNALIGNED, FLAGS2 + 12, this.eyeSkyLight);
		put4(b, SUN_PATH, (float) Math.sin(Math.toRadians(ShadeSky.SUN_TILT)), (float) Math.cos(Math.toRadians(ShadeSky.SUN_TILT)), 0f,
			this.gameTimeSeconds);
		put4(b, WX_LINE, -1e4f, 1e4f, 1f, 0f);
	}

	private void mat(MemorySegment b, int at, Matrix4f m) {
		m.get(this.matrix);
		for (int i = 0; i < 16; i++) b.set(JAVA_FLOAT_UNALIGNED, at + 4L * i, this.matrix[i]);
	}

	private static void put4(MemorySegment b, int at, float x, float y, float z, float w) {
		b.set(JAVA_FLOAT_UNALIGNED, at, x);
		b.set(JAVA_FLOAT_UNALIGNED, at + 4, y);
		b.set(JAVA_FLOAT_UNALIGNED, at + 8, z);
		b.set(JAVA_FLOAT_UNALIGNED, at + 12, w);
	}

	private static void put3(MemorySegment b, int at, float[] v, float w) {
		put4(b, at, v[0], v[1], v[2], w);
	}
}
