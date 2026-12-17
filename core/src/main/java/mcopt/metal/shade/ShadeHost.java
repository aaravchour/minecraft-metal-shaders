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

import java.util.Iterator;
import java.util.ServiceLoader;

/**
 * What the shared core (core/: ShadeOption, ShadeLang, Live, the clouds' and light shafts' settings, ...) asks of the game it runs in: the one place a Minecraft
 * version plugs into it. Each mod names its implementation in META-INF/services/mcopt.metal.shade.ShadeHost (26.x
 * ShadeHost26, 1.20.1 Host1201), found on first use, so no start-up order matters. Without one (a tool run outside the
 * game) the defaults below apply: English, the balanced preset, nothing recorded.
 */
public interface ShadeHost {
	/** The game's language code (en_us, es_mx, zh_cn, ...): ShadeLang's choice of texts. */
	default String languageCode() {
		return "";
	}

	/** The running quality preset, 0..3 (performance, balanced, quality, ultra): ShadeOption.tier defaults. */
	default int tier() {
		return 1;
	}

	/** Whether the shading runs at all (26.x Shade.ENABLED): CloudConfig.ENABLED, VlConfig.ENABLED. */
	default boolean enabled() {
		return true;
	}

	/** The running preset's name (performance, balanced, quality, ultra): the settings' start-up log lines. */
	default String preset() {
		return "balanced";
	}

	/** Whether the clouds drawn are the blocky style (ShadeClouds.blocky): CloudConfig.base keeps the blocky layer's height. */
	default boolean blockyClouds() {
		return false;
	}

	/** The text ShadeOption.set stores in the property for key (a mod may need a fresh String instance). */
	default String propertyText(String key, String text) {
		return text;
	}

	/** After ShadeOption.set stored key = text: a mod's reaction to the change (26.x: stop the GI warm-up). */
	default void afterSet(String key, String text) {
	}

	/** A setting to record for config/mcopt.properties: its text, or null for its default (the line is removed). */
	default void changed(String key, String value) {
	}

	/** The mod's host, or the defaults when none is registered. */
	static ShadeHost get() {
		return Holder.HOST;
	}

	final class Holder {
		static final ShadeHost HOST = load();

		private Holder() {
		}

		private static ShadeHost load() {
			Iterator<ShadeHost> it = ServiceLoader.load(ShadeHost.class, ShadeHost.class.getClassLoader()).iterator();
			if (it.hasNext()) return it.next();
			System.out.println("[mcopt] shade: no ShadeHost registered; core settings use their defaults");
			return new ShadeHost() {
			};
		}
	}
}
