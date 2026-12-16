/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */

package mcopt.metal.shade.vl;

/**
 * 1.20.1 stand-in for the 26.x VlNative: only VlConfig.warmUp (never called on 1.20.1) uses it. The 1.20.1 light shafts
 * reach mcvl.m through mcopt.legacy.Mm (ShadeVl.Native).
 */
final class VlNative {
	private VlNative() {
	}

	static long create(long ctx, long source, int flags, long err, int errCap) {
		throw new UnsupportedOperationException("not on 1.20.1");
	}

	static void free(long state) {
		throw new UnsupportedOperationException("not on 1.20.1");
	}
}
