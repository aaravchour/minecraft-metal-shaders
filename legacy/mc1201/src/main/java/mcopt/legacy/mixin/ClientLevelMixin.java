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

import mcopt.legacy.Shade1201;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Vanilla's fixed per-face darkening (0.5 down, 0.8/0.6 sides) baked into chunk colours, off while the 26.x shading lights
 * faces from their normals: both would darken twice. Overworld only, like the shading (the other dimensions keep vanilla's).
 */
@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
	@Inject(method = "getShade", at = @At("HEAD"), cancellable = true)
	private void mcopt$noFaceShade(Direction direction, boolean shade, CallbackInfoReturnable<Float> cir) {
		if (Shade1201.faceShadeOff && shade && ((ClientLevel) (Object) this).effects().skyType()
			== net.minecraft.client.renderer.DimensionSpecialEffects.SkyType.NORMAL) cir.setReturnValue(1f);
	}
}
