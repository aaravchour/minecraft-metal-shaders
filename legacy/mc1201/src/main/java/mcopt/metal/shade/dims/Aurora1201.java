/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */

package mcopt.metal.shade.dims;

import mcopt.metal.shade.clouds.CloudConfig;

/** 1.20.1: the 26.x aurora's nights (AuroraNights, shared) for mcopt.legacy.Dims1201, outside this package. */
public final class Aurora1201 {
	/** Bits of tonight: an aurora night anywhere cold enough (MILD), and one in the coldest biomes (COLD). */
	public static final int MILD = AuroraNights.MILD, COLD = AuroraNights.COLD;

	private Aurora1201() {
	}

	/** Which aurora night the night starting on day is; clouds: the 26.x clouds follow the weather (their clear-day share). */
	public static int tonight(long day, boolean clouds) {
		return AuroraNights.tonight(day, clouds ? CloudConfig.clearDays() : 0f, CloudConfig.SEED);
	}
}
