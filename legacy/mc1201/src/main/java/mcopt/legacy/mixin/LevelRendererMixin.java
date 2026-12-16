/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package mcopt.legacy.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import mcopt.legacy.Shade1201;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The 26.x shading's frame (Shade1201.beginLevel) and its overworld sky in place of vanilla's. */
@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
	@Inject(method = "renderLevel", at = @At("HEAD"))
	private void mcopt$shadeFrame(PoseStack poseStack, float partialTick, long nanos, boolean outline, Camera camera, GameRenderer gameRenderer,
	                              LightTexture lightTexture, Matrix4f projection, CallbackInfo ci) {
		Shade1201.beginLevel(poseStack, partialTick, camera, projection);
	}

	@Inject(method = "renderLevel", at = @At("RETURN"))
	private void mcopt$shadeEnd(PoseStack poseStack, float partialTick, long nanos, boolean outline, Camera camera, GameRenderer gameRenderer,
	                            LightTexture lightTexture, Matrix4f projection, CallbackInfo ci) {
		Shade1201.endLevel();
	}

	@Inject(method = "renderChunkLayer", at = @At("HEAD"))
	private void mcopt$waterCopy(RenderType type, PoseStack poseStack, double x, double y, double z, Matrix4f projection, CallbackInfo ci) {
		Shade1201.beforeChunkLayer(type);
	}

	@Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
	private void mcopt$clouds(PoseStack poseStack, Matrix4f projection, float partialTick, double x, double y, double z, CallbackInfo ci) {
		if (Shade1201.replaceClouds()) ci.cancel();
	}

	@Inject(method = "renderSky", at = @At("HEAD"), cancellable = true)
	private void mcopt$shadeSky(PoseStack poseStack, Matrix4f projection, float partialTick, Camera camera, boolean foggy, Runnable setupFog,
	                            CallbackInfo ci) {
		if (Shade1201.drawSky(camera, foggy)) {
			setupFog.run();
			ci.cancel();
		}
	}
}
