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
 * 1.20.1 stand-in for the 26.x ShadeCompile (libraries compiled off the render thread). Only CloudConfig.warmUp calls it,
 * which 1.20.1 never does: the clouds' library is built in place (mm.m mm_clouds_init).
 */
public final class ShadeCompile {
	private ShadeCompile() {
	}

	public static long library(long ctx, String source) {
		throw new UnsupportedOperationException("1.20.1 builds the clouds' library in mm_clouds_init");
	}
}
