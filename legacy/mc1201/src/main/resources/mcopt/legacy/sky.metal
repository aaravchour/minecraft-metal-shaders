// Copyright 2026 mcopt-shade contributors
//
// Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
// License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
// law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
// OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
// limitations under the License.
//
// 1.20.1: the overworld sky (mm.m mm_shade_sky), in place of vanilla's sky dome, sunrise fan and sun quad. Loaded after the
// 26.x shade_common.metal: a full-screen triangle, each pixel the atmosphere toward its view ray with the sun disc
// (shadeSkyColor, the 26.x M1 sky) behind the 26.x volumetric clouds (their screen history, shadeCloudsScreen: scattered
// light and transmittance; none while ShadeLook.clouds0.w is 0), exposed and tone-mapped like the shaded terrain. Loaded
// after shade_look.metal and shade_clouds.metal too. In the Nether and the End (shade_dims.metal, also loaded): the Nether's
// void as its smoke (shadeDimsFog) and the 26.x End sky (shadeEndSky) instead.

struct MmSky { float4 position [[position]]; float2 ndc; };

vertex MmSky mm_sky_vs(uint vid [[vertex_id]]) {
	MmSky o;
	o.ndc = float2(vid == 1 ? 3.0 : -1.0, vid == 2 ? 3.0 : -1.0); // GL's NDC (y up)
	o.position = float4(o.ndc.x, -o.ndc.y, 0.0, 1.0);           // rows in GL order, like every other draw
	return o;
}

fragment float4 mm_sky_fs(MmSky in [[stage_in]], constant ShadeFrame &f [[buffer(16)]], texture2d<half> lut [[texture(17)]],
                          sampler lutSampler [[sampler(13)]], constant ShadeLook &L [[buffer(17)]], texture2d<half> clouds [[texture(22)]],
                          texture2d<half> noise [[texture(24)]]) {
	float3 dir = normalize(shadeViewRay(in.ndc, f.invViewProj));
	if (f.flags.x == SHADE_DIM_NETHER) return float4(shadeFinish(shadeDimsFog(float3(0.0), float3(0.0), false, f, L, 1.0, false, noise), 0.0, f), 1.0);
	if (f.flags.x == SHADE_DIM_END) {
		float pixelAngle = 2.0 * atan(1.0 / max(abs(f.proj[1][1]), 1e-3)) * f.screen.w;
		return float4(shadeFinish(shadeEndSky(dir, f, L, noise, pixelAngle), 0.0, f), 1.0);
	}
	float4 cl = shadeCloudsScreen(dir, L, clouds);
	// the 26.x aurora (shade_dims.metal, ShadeLook.night.z): behind the clouds, in front of the atmosphere; one evaluation at
	// this pixel's footprint (no TAA here to integrate its per-pixel dither)
	float footprint = 2.0 * atan(1.0 / max(abs(f.proj[1][1]), 1e-3)) * f.screen.w;
	float3 aurora = shadeAurora(dir, f, L, noise, in.position.xy, footprint);
	bool lit = aurora.x + aurora.y + aurora.z > 0.0;
	if (cl.a >= 0.999 && !lit) return float4(shadeSkyColor(dir, lut, lutSampler, f), 1.0);
	// shadeSkyColor with the clouds in front of the atmosphere and the sun disc, before exposure and the tone curve
	float3 sky = shadeSkyLookup(dir, lut, lutSampler, f);
	float cosA = dot(dir, f.sunDirWorld.xyz);
	float x = (1.0 - cosA) / (1.0 - cos(SHADE_SUN_RADIUS));
	if (x < 1.3 && f.lightDirWorld.w > 0.5 && dir.y > -0.02) {
		float limb = 0.4 + 0.6 * sqrt(saturate(1.0 - x));
		sky += f.sunColor.rgb * (40.0 * (1.0 - smoothstep(0.85, 1.3, x)) * limb);
	}
	sky = cl.rgb + (sky + aurora) * cl.a;
	float vanillaSky = dir.y <= 0.0 ? 1.0 : saturate(min(16.0 / max(dir.y, 1e-3), 512.0) / max(f.fogSky.x, 1.0));
	return float4(shadeFinish(sky, vanillaSky, f), 1.0);
}

// The dimensions' tileable noise into the alpha of a 1024 x 512 target, once (mm.m dimsNoise; shadeDimsNoise reads it).
fragment half4 mm_noise_fs(MmSky in [[stage_in]]) {
	return half4(0.0h, 0.0h, 0.0h, half(shadeDimsBakeNoise(in.position.xy / float2(1024.0, 512.0))));
}
