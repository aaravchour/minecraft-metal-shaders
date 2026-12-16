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
 * 1.20.1's chunk shaders (rendertype_solid, _cutout, _cutout_mipped, _translucent) lit by the 26.x shading. Two edits, at
 * link time (GlslMsl.translate):
 * <ol>
 * <li>GLSL: the vertex stage stops multiplying the colour by vanilla's lightmap and passes what the light needs instead
 * (camera-relative position, face normal, block and sky light, vanilla's fog amount); the fragment stage then writes the bare
 * albedo while McoptShade is 1 (MetalGL sets it per draw from Shade1201), and vanilla's colour and fog otherwise.</li>
 * <li>MSL: the fragment gets the shading bindings (ShadeFrame at buffer 16, the sky-view LUT at texture 17 / sampler 13) and,
 * before it returns, turns that albedo into light with the 26.x shade_common.metal: shadeLit (sun, sky, torches),
 * shadeFogAir (fog into the sky behind) and shadeFinish (exposure, tone curve, the game's fog under water).</li>
 * </ol>
 * The shade_common.metal source is prepended unchanged.
 */
final class ShadeTerrain {
	private static final String VS_LIGHT = "vertexColor = Color * minecraft_sample_lightmap(Sampler2, UV2);";
	private static final String FS_FOG = "fragColor = linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);";
	static final String SHADE_UNIFORM = "McoptShade";

	private ShadeTerrain() {
	}

	/** {vs, fs} with the shading inputs, or null if this program isn't one of the chunk shaders. */
	static String[] patchGlsl(String vs, String fs) {
		if (!vs.contains("uniform vec3 ChunkOffset;") || !vs.contains(VS_LIGHT) || !fs.contains(FS_FOG) || !vs.contains("in vec3 Normal;")) return null;
		String vs2 = insertBeforeMain(vs, """
			out vec4 mcoptVanilla;
			out vec3 mcoptPos;
			out vec3 mcoptNrm;
			out vec2 mcoptLight;
			out float mcoptFog;
			uniform float FogStart;
			uniform float FogEnd;
			""").replace(VS_LIGHT, """
			vertexColor = Color;
			    mcoptVanilla = minecraft_sample_lightmap(Sampler2, UV2);
			    mcoptPos = pos;
			    mcoptNrm = Normal;
			    mcoptLight = clamp(vec2(UV2) / 240.0, 0.0, 1.0);
			    mcoptFog = vertexDistance <= FogStart ? 0.0 : (vertexDistance < FogEnd ? smoothstep(FogStart, FogEnd, vertexDistance) : 1.0);
			""");
		String fs2 = insertBeforeMain(fs, """
			in vec4 mcoptVanilla;
			in vec3 mcoptPos;
			in vec3 mcoptNrm;
			in vec2 mcoptLight;
			in float mcoptFog;
			uniform float McoptShade;
			""").replace(FS_FOG, """
			if (McoptShade > 0.5) {
			        fragColor = color;
			        // never true: keeps the light inputs alive for the MSL tail (ShadeTerrain.patchMsl)
			        if (mcoptFog < -1.0) fragColor.rgb += mcoptPos + mcoptNrm + vec3(mcoptLight, 0.0);
			    } else {
			        fragColor = linear_fog(color * mcoptVanilla, vertexDistance, FogStart, FogEnd, FogColor);
			    }
			""");
		return new String[] {vs2, fs2};
	}

	private static String insertBeforeMain(String src, String decls) {
		int at = src.indexOf("void main()");
		return at < 0 ? src : src.substring(0, at) + decls + "\n" + src.substring(at);
	}

	/** The fragment's MSL (SPIRV-Cross) with the 26.x lighting at its end; throws if its shape isn't the expected one. */
	static String patchMsl(String fsMsl, String shadeCommon) throws GlslMsl.Failure {
		String head = "fragment main0_out main0(";
		int sig = fsMsl.indexOf(head);
		int body = sig < 0 ? -1 : fsMsl.indexOf(")\n{", sig);
		int ret = fsMsl.lastIndexOf("    return out;\n}");
		if (sig < 0 || body < 0 || ret < body) throw new GlslMsl.Failure("shaded terrain: unexpected fragment shape\n" + fsMsl);
		String params = ", constant ShadeFrame& mcoptF [[buffer(16)]], texture2d<half> mcoptLut [[texture(17)]], sampler mcoptLutS [[sampler(13)]]";
		String tail = """
			    if (mcoptF.flags.x == SHADE_DIM_OVERWORLD) {
			        float4 c = out.fragColor;
			        half3 albedo = shadeToLinear(half3(saturate(c.rgb)));
			        half3 n = half3(normalize(in.mcoptNrm));
			        float3 lit = shadeLit(albedo, n, half(in.mcoptLight.y), half(in.mcoptLight.x), half(1.0), false, false, mcoptF);
			        lit = shadeFogAir(lit, in.mcoptPos, in.mcoptFog, mcoptLut, mcoptLutS, mcoptF);
			        out.fragColor = float4(shadeFinish(lit, in.mcoptFog, mcoptF), c.a);
			    }
			""";
		return shadeCommon + "\n" + fsMsl.substring(0, body) + params + fsMsl.substring(body, ret) + tail + fsMsl.substring(ret);
	}
}
