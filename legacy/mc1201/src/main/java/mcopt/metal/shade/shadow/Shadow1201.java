/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package mcopt.metal.shade.shadow;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

import com.mojang.blaze3d.vertex.VertexBuffer;
import mcopt.legacy.MetalGL;
import mcopt.legacy.mixin.LevelRendererAccess;
import mcopt.legacy.mixin.VertexBufferAccess;
import mcopt.metal.shade.LegacyFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3f;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED;

/**
 * 1.20.1: the sun's shadow map, the 26.x ShadowPass's two cascades over vanilla's chunks. Cascades: the shared 26.x
 * ShadowCascade, fitted as ShadowPass fits them (a near box of 32 blocks pushed 40% ahead of the view, redrawn every frame;
 * a far box of 128 blocks anchored in the world, redrawn every FAR_EVERY frames, when the camera has moved an eighth of it or
 * the light has turned). Casters: the game's own solid and cutout chunk buffers (MetalGL storage), drawn again from the light
 * by mm.m mm_shadow_render. Not cast yet: entities and translucent blocks.
 */
public final class Shadow1201 {
	public static final int RES = Integer.getInteger("mcopt.shade.shadowRes", 2048);
	private static final double NEAR = 32, DIST = 128;
	private static final double NEAR_BACK = 96, FAR_BACK = 64, DEPTH_FRONT = 32, CASTER_REACH = 192;
	private static final int FAR_EVERY = 4;
	private static final double LIGHT_COS = Math.cos(Math.toRadians(0.25));
	private static final int CASTER_BYTES = 40, CASCADE_BYTES = 80;
	private static final RenderType[] LAYERS = {RenderType.solid(), RenderType.cutoutMipped(), RenderType.cutout()};

	private final ShadowCascade[] cascades = {new ShadowCascade(), new ShadowCascade()};
	private final double[] light = new double[3];
	private final float[] matrix = new float[16];
	private final Arena arena = Arena.ofAuto();
	private final MemorySegment cascade = this.arena.allocate(CASCADE_BYTES, 16);
	private MemorySegment draws = this.arena.allocate(CASTER_BYTES * 4096L, 16);
	private int framesSinceFar = FAR_EVERY;
	private boolean drawFar;
	private double camX, camY, camZ;

	/**
	 * Fits this frame's cascades for the frame's light and camera and hands them to the frame (shadows on). Returns false (the
	 * frame's shadows off) when the light is too low to cast.
	 */
	public boolean prepare(LegacyFrame f, Vector3f forward) {
		float[] l = f.lightDir();
		if (l[1] < 0.04f) {
			this.cascades[1].valid = false;
			return f.shadows = false;
		}
		this.light[0] = l[0];
		this.light[1] = l[1];
		this.light[2] = l[2];
		double x = f.cameraX, y = f.cameraY, z = f.cameraZ;
		this.camX = x;
		this.camY = y;
		this.camZ = z;
		ViewArea area = ((LevelRendererAccess) Minecraft.getInstance().levelRenderer).mcopt$viewArea();
		double reach = l[1] < 0.25 && area != null ? Math.max(CASTER_REACH, Minecraft.getInstance().options.getEffectiveRenderDistance() * 16.0)
			: CASTER_REACH;
		double shift = 0.4 * NEAR;
		this.cascades[0].fit(this.light, x + forward.x * shift, y + forward.y * shift, z + forward.z * shift, NEAR, RES, NEAR_BACK, DEPTH_FRONT, reach);
		ShadowCascade far = this.cascades[1];
		double dx = x - far.cx, dy = y - far.cy, dz = z - far.cz;
		boolean moved = dx * dx + dy * dy + dz * dz > (DIST / 8) * (DIST / 8);
		boolean turned = far.z[0] * l[0] + far.z[1] * l[1] + far.z[2] * l[2] < LIGHT_COS;
		this.drawFar = !far.valid || moved || turned || ++this.framesSinceFar >= FAR_EVERY;
		if (this.drawFar) {
			far.fit(this.light, x, y, z, DIST, RES, FAR_BACK, DEPTH_FRONT, reach);
			this.framesSinceFar = 0;
		}
		for (int c = 0; c < 2; c++) this.cascades[c].matrix(x, y, z, f.shadowMatrices, c * 16);
		f.shadowTexelUv = 1f / RES;
		f.shadowTexel0 = (float) this.cascades[0].texelWorld();
		f.shadowTexel1 = (float) this.cascades[1].texelWorld();
		f.shadowNear = (float) NEAR;
		f.shadowFar = (float) DIST;
		return f.shadows = true;
	}

	/** Draws the cascades due this frame (after prepare returned true; between passes, before the level's first). */
	public void render() {
		Minecraft mc = Minecraft.getInstance();
		ViewArea area = ((LevelRendererAccess) mc.levelRenderer).mcopt$viewArea();
		if (area == null) return;
		long atlas = MetalGL.textureHandle(mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getId());
		for (int c = 0; c < 2; c++) {
			if (c == 1 && !this.drawFar) continue;
			ShadowCascade sc = this.cascades[c];
			int n = this.casters(area, sc);
			sc.matrix(this.camX, this.camY, this.camZ, this.matrix, 0);
			for (int i = 0; i < 16; i++) this.cascade.set(JAVA_FLOAT_UNALIGNED, 4L * i, this.matrix[i]);
			float depthPerTexel = (float) (sc.texelWorld() / sc.depthRange());
			this.cascade.set(JAVA_FLOAT_UNALIGNED, 64, depthPerTexel);
			MetalGL.shadowRender(c, this.cascade, this.draws, n, atlas, -1f, -3f * depthPerTexel);
		}
	}

	/** The solid and cutout chunk layers that can cast into cascade sc, as mm_shadow_render's draw records; their count. */
	private int casters(ViewArea area, ShadowCascade sc) {
		int n = 0;
		long[] storage = new long[2];
		for (ChunkRenderDispatcher.RenderChunk rc : area.chunks) {
			ChunkRenderDispatcher.CompiledChunk compiled = rc.compiled.get();
			if (compiled == ChunkRenderDispatcher.CompiledChunk.UNCOMPILED || compiled.hasNoRenderableLayers()) continue;
			AABB bb = rc.getBoundingBox();
			if (!sc.casts(bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ)) continue;
			BlockPos o = rc.getOrigin();
			for (int k = 0; k < LAYERS.length; k++) {
				if (compiled.isEmpty(LAYERS[k])) continue;
				VertexBuffer vb = rc.getBuffer(LAYERS[k]);
				VertexBufferAccess a = (VertexBufferAccess) vb;
				int quads = a.mcopt$indexCount() / 6;
				if (quads == 0 || !MetalGL.bufferStorage(a.mcopt$vertexBufferId(), storage)) continue;
				if ((n + 1L) * CASTER_BYTES > this.draws.byteSize()) {
					MemorySegment bigger = this.arena.allocate(this.draws.byteSize() * 2, 16);
					bigger.copyFrom(this.draws);
					this.draws = bigger;
				}
				long at = (long) n * CASTER_BYTES;
				this.draws.set(JAVA_LONG_UNALIGNED, at, storage[0]);
				this.draws.set(JAVA_LONG_UNALIGNED, at + 8, storage[1]);
				this.draws.set(JAVA_INT_UNALIGNED, at + 16, quads);
				this.draws.set(JAVA_INT_UNALIGNED, at + 20, k == 0 ? 0 : 1);
				this.draws.set(JAVA_FLOAT_UNALIGNED, at + 24, (float) (o.getX() - this.camX));
				this.draws.set(JAVA_FLOAT_UNALIGNED, at + 28, (float) (o.getY() - this.camY));
				this.draws.set(JAVA_FLOAT_UNALIGNED, at + 32, (float) (o.getZ() - this.camZ));
				n++;
			}
		}
		return n;
	}
}
