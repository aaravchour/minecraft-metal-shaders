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
 * 1.20.1 stand-in for the 26.x Shade (the shading's switches) with what the shared cloud code reads (CloudConfig): the
 * shading is on whenever this mod shades, at the 26.x Balanced preset.
 */
public final class Shade {
	public static final boolean ENABLED = true;
	public static final int TIER = 1;
	public static final String PRESET = "balanced";

	private Shade() {
	}
}
