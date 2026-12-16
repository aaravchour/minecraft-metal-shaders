/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package mcopt.legacy;

/**
 * The game's world shaders lit by the 26.x shading: the chunk shaders (rendertype_solid, _cutout, _cutout_mipped,
 * _translucent) and the entity shaders (rendertype_entity_*, _armor_cutout_no_cull, _item_entity_translucent_cull: mobs,
 * players, block entities, dropped items). Two edits, at link time (GlslMsl.translate):
 * <ol>
 * <li>GLSL: while McoptShade is 1 (MetalGL sets it per draw from Shade1201: inside the overworld's level render only, so the
 * hand and GUI keep vanilla's look) the vertex stage leaves out vanilla's light (lightmap, entity "cardinal" lights) and passes
 * what the 26.x light needs instead: camera-relative world position, world normal, block and sky light, vanilla's fog amount
 * (-1 when not shaded); the fragment stage then writes the bare albedo instead of fogging it.</li>
 * <li>MSL: the fragment gets the shading bindings (ShadeFrame at buffer 16, the sun's shadow map at texture 16 / sampler 12,
 * the sky-view LUT at texture 17 / sampler 13) and, before it returns, turns that albedo into light with the 26.x
 * shade_common.metal: shadeShadow, shadeLit (sun, sky, torches), shadeFogAir (fog into the sky behind) and shadeFinish
 * (exposure, tone curve, the game's fog under water).</li>
 * </ol>
 * The shade_common.metal source is prepended unchanged.
 */
final class ShadeTerrain {
	private static final String FS_FOG = "fragColor = linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);";
	// chunks
	private static final String VS_LIGHT = "vertexColor = Color * minecraft_sample_lightmap(Sampler2, UV2);";
	// entities
	private static final String VS_MIX = "minecraft_mix_light(Light0_Direction, Light1_Direction, Normal, Color)";
	private static final String VS_LIGHTMAP = "texelFetch(Sampler2, UV2 / 16, 0)";
	static final String SHADE_UNIFORM = "McoptShade";

	private ShadeTerrain() {
	}

	/** {vs, fs} with the shading inputs, or null if this program is none of the shaders lit this way. */
	/** Whether this program's sources are the chunk shaders' (the ones that draw water). */
	static boolean isChunk(String vs) {
		return vs.contains("uniform vec3 ChunkOffset;");
	}

	static String[] patchGlsl(String vs, String fs) {
		if (!fs.contains(FS_FOG) || !vs.contains("in vec3 Normal;") || !vs.contains("in ivec2 UV2;")) return null;
		boolean chunk = vs.contains("uniform vec3 ChunkOffset;") && vs.contains(VS_LIGHT) && vs.contains("vec3 pos = Position + ChunkOffset;");
		boolean entity = !chunk && vs.contains(VS_MIX) && vs.contains("uniform mat3 IViewRotMat;") && vs.contains("vertexDistance = ");
		if (!chunk && !entity) return null;
		String v;
		String tail;
		if (chunk) {
			v = vs.replace(VS_LIGHT, "vertexColor = McoptShade > 0.5 ? Color : Color * minecraft_sample_lightmap(Sampler2, UV2);");
			tail = "    mcoptPos = pos;\n    mcoptNrm = Normal;\n";
		} else {
			v = vs.replace(VS_MIX, "(McoptShade > 0.5 ? Color : " + VS_MIX + ")")
				.replace(VS_LIGHTMAP, "(McoptShade > 0.5 ? vec4(1.0) : " + VS_LIGHTMAP + ")");
			tail = "    mcoptPos = IViewRotMat * Position;\n    mcoptNrm = IViewRotMat * Normal;\n";
		}
		tail += """
			    mcoptLight = clamp(vec2(UV2) / 240.0, 0.0, 1.0);
			    mcoptFog = McoptShade < 0.5 ? -1.0
			        : vertexDistance <= FogStart ? 0.0 : (vertexDistance < FogEnd ? smoothstep(FogStart, FogEnd, vertexDistance) : 1.0);
			""";
		StringBuilder decls = new StringBuilder("""
			out vec3 mcoptPos;
			out vec3 mcoptNrm;
			out vec2 mcoptLight;
			out float mcoptFog;
			uniform float McoptShade;
			""");
		if (!v.contains("uniform float FogStart;")) decls.append("uniform float FogStart;\n");
		if (!v.contains("uniform float FogEnd;")) decls.append("uniform float FogEnd;\n");
		v = insertBeforeMain(v, decls.toString());
		int end = v.lastIndexOf('}');
		if (end < 0) return null;
		v = v.substring(0, end) + tail + v.substring(end);
		String f = insertBeforeMain(fs, """
			in vec3 mcoptPos;
			in vec3 mcoptNrm;
			in vec2 mcoptLight;
			in float mcoptFog;
			uniform float McoptShade;
			""").replace(FS_FOG, """
			if (McoptShade > 0.5) {
			        fragColor = color;
			        // never true: keeps the light inputs alive for the MSL tail (ShadeTerrain.patchMsl)
			        if (mcoptFog < -2.0) fragColor.rgb += mcoptPos + mcoptNrm + vec3(mcoptLight, 0.0);
			    } else {
			        """ + FS_FOG + """

			    }
			""");
		return new String[] {v, f};
	}

	private static String insertBeforeMain(String src, String decls) {
		int at = src.indexOf("void main()");
		return at < 0 ? src : src.substring(0, at) + decls + "\n" + src.substring(at);
	}

	/**
	 * The fragment's MSL (SPIRV-Cross) with the 26.x lighting at its end; throws if its shape isn't the expected one. water:
	 * the shade library with the 26.x water module (Shade1201.waterLibrary) for the chunk shaders (the water sprite's pixels go
	 * through mm_water), or null.
	 */
	static String patchMsl(String fsMsl, String shadeCommon, String water) throws GlslMsl.Failure {
		String head = "fragment main0_out main0(";
		int sig = fsMsl.indexOf(head);
		int body = sig < 0 ? -1 : fsMsl.indexOf(")\n{", sig);
		int ret = fsMsl.lastIndexOf("    return out;\n}");
		if (sig < 0 || body < 0 || ret < body) throw new GlslMsl.Failure("shaded world: unexpected fragment shape\n" + fsMsl);
		String params = ", constant ShadeFrame& mcoptF [[buffer(16)]], depth2d_array<float> mcoptShadow [[texture(16)]],"
			+ " sampler mcoptCmp [[sampler(12)]], texture2d<half> mcoptLut [[texture(17)]], sampler mcoptLutS [[sampler(13)]],"
			+ " constant ShadeLook& mcoptL [[buffer(17)]], texture2d<half> mcoptCloudShadow [[texture(23)]],"
			+ " texture2d<half> mcoptClouds [[texture(22)]], texture2d<half> mcoptNoise [[texture(24)]]";
		if (water != null) {
			params += ", constant ShadeWaterParams& mcoptW [[buffer(23)]], texture2d<half> mcoptScene [[texture(18)]],"
				+ " depth2d<float> mcoptDepth [[texture(19)]], texture2d<half> mcoptWaves [[texture(20)]], texture2d<float> mcoptHz [[texture(21)]],"
				+ " float4 mcoptFrag [[position]]";
		}
		String tail = """
			    if (in.mcoptFog >= 0.0 && (mcoptF.flags.x == SHADE_DIM_NETHER || mcoptF.flags.x == SHADE_DIM_END)) {
			        // the 26.x Nether and End (shade_dims.metal): torch light, then the dimension's ambient, the Nether's lava
			        // up-light or the End's key light (its shadow map), and the dimension's fog
			        float4 c = out.fragColor;
			        half3 albedo = shadeToLinear(half3(saturate(c.rgb)));
			        float3 p = in.mcoptPos;
			        float3 nf = in.mcoptNrm;
			        nf = dot(nf, nf) > 1e-6 ? normalize(nf) : float3(0.0, 1.0, 0.0);
			        bool plant = abs(nf.y) < 0.05 && abs(nf.x) > 0.3 && abs(nf.z) > 0.3;
			        if (dot(nf, p) > 0.0) nf = -nf;
			        half3 n = half3(nf);
			        half shadow = mcoptF.flags.x == SHADE_DIM_END ? shadeShadow(mcoptShadow, mcoptCmp, mcoptF, p, n, plant) : 1.0h;
			        float3 lit = shadeLit(albedo, n, 0.0h, half(in.mcoptLight.x), 0.0h, plant, plant, mcoptF)
			            + shadeLitDimsExtra(albedo, n, shadow, plant, plant, p, mcoptF, mcoptL);
			        lit = shadeDimsFog(lit, p, true, mcoptF, mcoptL, 1.0, false, mcoptNoise);
			        out.fragColor = float4(shadeFinish(lit, in.mcoptFog, mcoptF), c.a);
			    }
			    if (in.mcoptFog >= 0.0 && mcoptF.flags.x == SHADE_DIM_OVERWORLD) {
			        float4 c = out.fragColor;
			        half3 albedo = shadeToLinear(half3(saturate(c.rgb)));
			        float3 p = in.mcoptPos;
			        float3 nf = in.mcoptNrm;
			        nf = dot(nf, nf) > 1e-6 ? normalize(nf) : float3(0.0, 1.0, 0.0);
			        // crossed plant quads (grass, flowers, saplings: diagonal, level normals) are thin two-sided foliage, as the
			        // 26.x shading treats unassigned quads: lit through, shadow offset toward the light only
			        bool plant = abs(nf.y) < 0.05 && abs(nf.x) > 0.3 && abs(nf.z) > 0.3;
			        if (dot(nf, p) > 0.0) nf = -nf; // toward the camera: two-sided quads (plants, capes) light their seen side
			        half3 n = half3(nf);
			        // the sun's shadow map, then the 26.x clouds' shadows (1 while they don't draw: ShadeLook.clouds0.z is 0)
			        half cloudShade = half(shadeCloudShadow(p, mcoptL, mcoptCloudShadow));
			        half shadow = shadeShadow(mcoptShadow, mcoptCmp, mcoptF, p, n, plant) * cloudShade;
			        float3 lit;
			        float alpha = c.a;
			MCOPT_WATER
			        lit = shadeLit(albedo, n, half(in.mcoptLight.y), half(in.mcoptLight.x), shadow, plant, plant, mcoptF);
			        lit = shadeFogAir(lit, p, in.mcoptFog, mcoptLut, mcoptLutS, mcoptF);
			        // terrain fading out at the render distance fades into the sky the sky pass draws, its clouds included
			        // (sky.metal: clouds + sky x T); without it, far fogged hills and trees read as cloudless holes in the sky
			        float edge = in.mcoptFog * (1.0 - mcoptF.fogColor.a);
			        if (edge > 0.002) {
			            float4 cl = shadeCloudsScreen(normalize(p), mcoptL, mcoptClouds);
			            lit = mix(lit, cl.rgb + lit * cl.a, edge);
			        }
			        out.fragColor = float4(shadeFinish(lit, in.mcoptFog, mcoptF), alpha);
			    }
			""";
		// the water sprite's pixels (once the scene behind is copied): the 26.x water, opaque (it draws what is behind itself)
		tail = tail.replace("MCOPT_WATER\n", water == null ? "" : """
			        int sprite = mm_water_sprite(in.texCoord0, mcoptW);
			        if (sprite > 0 && mcoptW.state.x > 0.5) {
			            half wshadow = shadeShadow(mcoptShadow, mcoptCmp, mcoptF, p, half3(0.0h, 1.0h, 0.0h), false) * cloudShade;
			            lit = mm_water(sprite, p, nf, in.texCoord0, mcoptFrag, half3(saturate(in.vertexColor.rgb)), half(in.mcoptLight.y),
			                           half(in.mcoptLight.x), wshadow, mcoptF, mcoptW, mcoptLut, mcoptLutS, mcoptScene, mcoptDepth, mcoptWaves, mcoptHz);
			            alpha = 1.0;
			        } else
			""");
		return (water != null ? water : shadeCommon) + "\n" + fsMsl.substring(0, body) + params + fsMsl.substring(body, ret) + tail
			+ fsMsl.substring(ret);
	}
}
