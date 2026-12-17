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

/**
 * 1.20.1 stand-in for the 26.x ShadeLook (struct ShadeLook, shade_look.metal): its byte offsets the clouds write
 * (CloudParams.packLook) and read on 1.20.1, and the light-colour grade Look2 uses. The rest of the struct stays zero.
 */
public final class ShadeLook {
	public static final int SIZE = 1280;
	public static final int VIEW_PROJ = 0, CLOUD_SHADOW_VP = 192, CLOUDS0 = 528, CLOUDS1 = 544, TIER = 800;

	private ShadeLook() {
	}
}
