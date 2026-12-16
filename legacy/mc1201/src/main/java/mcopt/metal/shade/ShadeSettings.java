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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 1.20.1: the settings screen's file, config/mcopt.properties (the 26.x one's format: one mcopt.* key=value a line). load
 * puts its keys into the system properties at window creation, before any shading class reads its switches (a key given on
 * the command line wins); ShadeOption.set records a change (changed) and the screen writes them when it closes (save).
 */
public final class ShadeSettings {
	private static final Map<String, String> CHANGED = new LinkedHashMap<>();

	private ShadeSettings() {
	}

	/** The mcopt.* keys of gameDir/config/mcopt.properties into the system properties, where the command line didn't set them. */
	public static void load(Path gameDir) {
		Path file = gameDir.resolve("config").resolve("mcopt.properties");
		if (!Files.exists(file)) return;
		try {
			for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
				String t = line.trim();
				int eq = t.indexOf('=');
				if (t.startsWith("#") || eq <= 0) continue;
				String key = t.substring(0, eq).trim(), value = t.substring(eq + 1).trim();
				if (key.startsWith("mcopt.") && System.getProperty(key) == null) System.setProperty(key, value);
			}
		} catch (IOException e) {
			System.out.println("[mcopt] shade: could not read the shader settings: " + e);
		}
	}

	/** (ShadeOption.set) A setting's text, or null for its default (its line is removed). The property is set by the caller. */
	static synchronized void changed(String key, String value) {
		CHANGED.put(key, value);
	}

	/** Writes the changed settings to config/mcopt.properties (each key's line replaced, or added at the end). */
	public static synchronized void save(Path gameDir) {
		if (CHANGED.isEmpty()) return;
		Path file = gameDir.resolve("config").resolve("mcopt.properties");
		try {
			List<String> lines = Files.exists(file) ? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8)) : new ArrayList<>();
			boolean header = lines.stream().anyMatch(l -> l.startsWith("# Ajustes de shaders") || l.startsWith("# Shader settings"));
			for (Map.Entry<String, String> e : CHANGED.entrySet()) {
				boolean found = false;
				for (int i = lines.size() - 1; i >= 0; i--) {
					String t = lines.get(i).trim();
					if (t.startsWith(e.getKey() + "=") || t.startsWith(e.getKey() + " ")) {
						if (e.getValue() == null) lines.remove(i);
						else lines.set(i, e.getKey() + "=" + e.getValue());
						found = true;
					}
				}
				if (!found && e.getValue() != null) {
					if (!header) {
						lines.add("# Shader settings (also from the pause menu: Shaders...)");
						header = true;
					}
					lines.add(e.getKey() + "=" + e.getValue());
				}
			}
			Files.createDirectories(file.getParent());
			Files.write(file, lines, StandardCharsets.UTF_8);
			System.out.println("[mcopt] shade: settings saved: " + CHANGED);
			CHANGED.clear();
		} catch (IOException e) {
			System.out.println("[mcopt] shade: could not save the shader settings: " + e);
		}
	}

	/** A player gain (mcopt.shade.user.NAME, 1 = as released), read live: the screen's sliders change it while playing. */
	public static float user(String name) {
		String v = System.getProperty("mcopt.shade.user." + name);
		if (v == null) return 1f;
		try {
			float f = Float.parseFloat(v.trim());
			return Float.isFinite(f) ? Math.max(0f, f) : 1f;
		} catch (NumberFormatException e) {
			return 1f;
		}
	}
}
