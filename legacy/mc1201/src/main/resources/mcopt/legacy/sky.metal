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
// (shadeSkyColor, the 26.x M1 sky), exposed and tone-mapped like the shaded terrain.

struct MmSky { float4 position [[position]]; float2 ndc; };

vertex MmSky mm_sky_vs(uint vid [[vertex_id]]) {
	MmSky o;
	o.ndc = float2(vid == 1 ? 3.0 : -1.0, vid == 2 ? 3.0 : -1.0); // GL's NDC (y up)
	o.position = float4(o.ndc.x, -o.ndc.y, 0.0, 1.0);           // rows in GL order, like every other draw
	return o;
}

fragment float4 mm_sky_fs(MmSky in [[stage_in]], constant ShadeFrame &f [[buffer(16)]], texture2d<half> lut [[texture(17)]],
                          sampler lutSampler [[sampler(13)]]) {
	float3 dir = normalize(shadeViewRay(in.ndc, f.invViewProj));
	return float4(shadeSkyColor(dir, lut, lutSampler, f), 1.0);
}
