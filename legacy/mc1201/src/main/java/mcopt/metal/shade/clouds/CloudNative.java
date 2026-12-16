/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */

package mcopt.metal.shade.clouds;

/**
 * 1.20.1 stand-in for the 26.x CloudNative: only CloudConfig.warmUp (never called on 1.20.1) uses it. The 1.20.1 clouds
 * reach mcclouds.m through mcopt.legacy.Mm (ShadeClouds.Native).
 */
final class CloudNative {
	private CloudNative() {
	}

	static int warm(long ctx, long lib, int looks) {
		throw new UnsupportedOperationException("not on 1.20.1");
	}

	static int warmLean(long ctx, long lib, int devBits, int modeBits, float style, int looks) {
		throw new UnsupportedOperationException("not on 1.20.1");
	}
}
