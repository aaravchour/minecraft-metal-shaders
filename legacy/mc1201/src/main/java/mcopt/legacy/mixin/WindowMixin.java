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

import com.mojang.blaze3d.platform.Window;
import mcopt.legacy.MetalGL;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Metal starts as soon as the game's window exists: the window's constructor makes no GlStateManager call, and the game makes
 * its first GL objects only after it returns. GLFW's OpenGL context stays (GLFW needs it), but nothing draws into it.
 */
@Mixin(Window.class)
public abstract class WindowMixin {
	@Inject(method = "<init>", at = @At("RETURN"))
	private void mm$init(CallbackInfo ci) {
		// the settings screen's choices (config/mcopt.properties) before any shading class reads its switches
		mcopt.metal.shade.ShadeSettings.load(net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir());
		MetalGL.init(((Window) (Object) this).getWindow(), true);
	}

	@Inject(method = "updateVsync", at = @At("HEAD"))
	private void mm$vsync(boolean vsync, CallbackInfo ci) {
		MetalGL.setVsync(vsync);
	}
}
