/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package mcopt.metal.shade;

import net.minecraft.client.Minecraft;

/** The 1.20.1 game for the shared core (ShadeHost; META-INF/services/mcopt.metal.shade.ShadeHost): no presets (balanced). */
public final class Host1201 implements ShadeHost {
	@Override
	public String languageCode() {
		Minecraft mc = Minecraft.getInstance();
		return mc != null && mc.options != null && mc.options.languageCode != null ? mc.options.languageCode : "";
	}

	@Override
	public void changed(String key, String value) {
		ShadeSettings.changed(key, value);
	}
}
