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

import static mcopt.metal.shade.ShadeOption.choice;
import static mcopt.metal.shade.ShadeOption.pct;
import static mcopt.metal.shade.ShadeOption.pctInt;
import static mcopt.metal.shade.ShadeOption.toggle;

import java.util.List;

/**
 * 1.20.1: the settings screen's pages (ShadeScreen1201), the 26.x ShadeOptions' entries for what 1.20.1 has, with their
 * texts (so the Chinese tables, keyed by the English text, apply) and keys. Switches that build passes apply at the next
 * start (marked *); the gains apply live.
 */
public final class Options1201 {
	/** A page: its title (Spanish, English) and its options. */
	public record Page(String es, String en, List<ShadeOption> options) {
		public String title() {
			return ShadeLang.t(this.es, this.en);
		}
	}

	private static final String U = "mcopt.shade.user.";

	public static final List<Page> PAGES = List.of(
		new Page("Shaders", "Shaders", List.of(
			toggle("mcopt.shade", "Shaders", "Shaders", "La iluminación, el cielo y la niebla de Metal Shaders. No: el aspecto del juego.",
				"Metal Shaders' lighting, sky and fog. Off: the game's own look.", true).restart(),
			toggle("mcopt.shade.water", "Agua", "Water", "Olas, reflejos del cielo, refracción, espuma y cáusticas.",
				"Waves, sky reflections, refraction, foam and caustics.", true).restart(),
			toggle("mcopt.shade.dims", "Nether y End", "Nether and End", "La luz, la niebla y el cielo propios del Nether y del End.",
				"The Nether's and the End's own light, fog and sky.", true).restart())),
		new Page("Sombras", "Shadows", List.of(
			toggle("mcopt.shade.shadows", "Sombras", "Shadows", "Sombras del sol y de la luna.", "Shadows from the sun and the moon.", true).restart(),
			choice("mcopt.shade.shadowRes", "Resolución", "Resolution", "Detalle de las sombras. Más alto = más nítidas y más lentas.",
				"Shadow detail. Higher = sharper and slower.", new String[] {"1024", "2048", "3072", "4096"}, new String[] {"1024", "2048", "3072", "4096"},
				new String[] {"1024", "2048", "3072", "4096"}, () -> 1).restart())),
		new Page("Cielo", "Sky", List.of(
			toggle("mcopt.shade.clouds", "Nubes volumétricas", "Volumetric clouds", "Nubes 3D con el tiempo del día. No: las del juego.",
				"3D clouds with the day's weather. Off: the game's.", true).restart(),
			toggle("mcopt.shade.vl", "Rayos de sol", "God rays", "Rayos de luz entre árboles, montañas y nubes.",
				"Light shafts through trees, ridges and clouds.", true).restart(),
			pctInt(U + "godrays", "Intensidad", "Strength", "Todos los rayos de luz. 0 = apagados (más FPS).", "All the light shafts. 0 = off (more FPS).", 0, 200, 100),
			choice("mcopt.shade.aurora", "Auroras", "Auroras", "Cada cuánto salen auroras en las noches despejadas (más en biomas fríos).",
				"How often auroras show on clear nights (more in cold biomes).", new String[] {"off", "rare", "auto", "always"},
				new String[] {"Nunca", "Pocas", "Normal", "Siempre"}, new String[] {"Never", "Rare", "Normal", "Always"}, () -> 2),
			pct(U + "auroraBrightness", "Brillo de auroras", "Aurora brightness", "Qué tan intensas son las auroras.", "How bright auroras are.", 0, 300, 100))),
		new Page("Nether y End", "Nether and End", List.of(
			pct(U + "netherFog", "Niebla del Nether", "Nether fog", "Qué tan espesa es la niebla del Nether.", "How thick the Nether's fog is.", 0, 300, 100),
			pct(U + "netherFogGlow", "Brillo de la niebla", "Fog glow", "Qué tanto brilla la niebla del Nether.", "How much the Nether's fog glows.", 0, 300, 100),
			pct(U + "netherLight", "Luz del ambiente", "Ambient light", "La luz general del Nether.", "The Nether's overall light.", 0, 300, 100),
			pct(U + "lavaGlow", "Brillo de la lava", "Lava glow", "La luz de los mares de lava hacia arriba.", "The lava seas' light upward.", 0, 300, 100),
			pct(U + "endFog", "Niebla del End", "End fog", "Qué tan espesa es la niebla del End.", "How thick the End's fog is.", 0, 300, 100),
			pct(U + "endLight", "Luz del End", "End light", "La luz general del End.", "The End's overall light.", 0, 300, 100),
			pct(U + "endSky", "Cielo del End", "End sky", "Brillo del cielo del End.", "How bright the End's sky is.", 0, 300, 100),
			choice("mcopt.shade.blackHole", "Agujero negro", "Black hole",
				"La estrella oscura del End se vuelve un agujero negro, con su disco de acreción y la luz que curva.",
				"The End's dark star becomes a black hole, with its accretion disk and the light it bends.", new String[] {"off", "small", "large"},
				new String[] {"No", "Pequeño", "Grande"}, new String[] {"Off", "Small", "Large"}, () -> 0),
			pct(U + "blackHoleDisk", "Brillo del disco", "Disk brightness", "Qué tan brillante es el disco del agujero negro.",
				"How bright the black hole's disk is.", 0, 400, 100))));

	private Options1201() {
	}
}
