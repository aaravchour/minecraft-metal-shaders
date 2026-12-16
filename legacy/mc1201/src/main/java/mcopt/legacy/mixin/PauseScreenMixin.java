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

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import mcopt.metal.shade.ShadeLang;
import mcopt.metal.shade.ShadeScreen1201;

/** The pause menu's "Shaders..." (mcopt.metal.shade.ShadeScreen1201), at its foot, as the 26.x one; with the shading off too. */
@Mixin(PauseScreen.class)
abstract class PauseScreenMixin extends Screen {
	protected PauseScreenMixin(Component title) {
		super(title);
	}

	@Inject(method = "init", at = @At("TAIL"))
	private void mcopt$shadersButton(CallbackInfo ci) {
		if (this.minecraft == null || this.minecraft.level == null || "false".equals(System.getProperty("mcopt.shade.settingsButton"))) return;
		Screen self = this;
		this.addRenderableWidget(Button.builder(Component.literal("Shaders..."), b -> this.minecraft.setScreen(new ShadeScreen1201(self)))
			.tooltip(Tooltip.create(Component.literal(ShadeLang.t("Ajustes de los shaders: sombras, agua, nubes, rayos de sol, auroras, Nether y End.",
				"Shader settings: shadows, water, clouds, god rays, auroras, Nether and End."))))
			.bounds(this.width / 2 - 102, this.height - 28, 204, 20).build());
	}
}
