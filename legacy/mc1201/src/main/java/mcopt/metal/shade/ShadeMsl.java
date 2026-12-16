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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 1.20.1 stand-in for the 26.x ShadeMsl: the shading library's prelude as the clouds' passes need it (CloudConfig.source)
 * and the shared MSL resources (the jar's /mcopt/shade, copied from the 26.x resources by build.gradle).
 */
public final class ShadeMsl {
	private static String prelude;

	private ShadeMsl() {
	}

	/** The 26.x prelude without the dynamic lights (1.20.1 has none yet) or its haze defines (their defaults). */
	public static String prelude() {
		if (prelude == null) {
			prelude = "#define MCOPT_SHADE\n" + resource("shade_look.metal") + "\n" + resource("shade_common.metal") + "\n" + resource("shade_clouds.metal")
				+ "\n" + resource("shade_m2.metal") + "\n" + resource("shade_dims.metal") + "\n";
		}
		return prelude;
	}

	public static String resource(String name) {
		try (InputStream in = ShadeMsl.class.getResourceAsStream("/mcopt/shade/" + name)) {
			return new String(Objects.requireNonNull(in, name).readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
