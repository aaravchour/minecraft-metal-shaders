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

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * 1.20.1 stand-in for the 26.x ShadeFrame: only the fields the shared cloud code (CloudParams.pack) and the light shafts'
 * port (mcopt.metal.shade.vl.ShadeVl) read, filled each
 * frame from LegacyFrame (cloudFrame), which packs the GPU's struct ShadeFrame itself. Matrices in the 26.x clip space
 * (reversed z), camera-relative world.
 */
public final class ShadeFrame {
	public final Matrix4f proj = new Matrix4f(), viewProj = new Matrix4f(), prevViewProj = new Matrix4f();
	public final Vector3f sunDir = new Vector3f(0, 1, 0), moonDir = new Vector3f(0, -1, 0);
	public ShadeSky.Result sky = new ShadeSky.Result();
	public double cameraX, cameraY, cameraZ;
	/** No TAA on 1.20.1 yet: no jitter. */
	public float jitterX, jitterY, prevJitterX, prevJitterY, mie = 1f, rain, thunder;
	/** 0 noon, 0.25 sunset, 0.5 midnight, 0.75 sunrise; seconds of game and real time (the water's clock). */
	public float dayTime, gameTimeSeconds, waterTime;
	public int eyeSkyLight = 15, waterSkyLight = 15;
	public boolean underwater;

	/** The rain the sky shows (26.x: less over dry biomes; 1.20.1 has no such relief yet). */
	public float skyRain() {
		return this.rain;
	}

	/** The rain's fog (26.x: x mcopt.shade.look.rainFog, 1, and 0.6). */
	public float rainFogAmount() {
		return this.rain * 0.6f;
	}
}
