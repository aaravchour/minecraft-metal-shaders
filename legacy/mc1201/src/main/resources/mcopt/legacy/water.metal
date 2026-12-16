// Copyright 2026 mcopt-shade contributors
//
// Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
// License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
// law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
// OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
// limitations under the License.
//
// 1.20.1: water through the 26.x water module (water.metal: waves, Fresnel sky reflection, refraction and absorption of the
// scene behind, foam, caustics, the sun's glint, the view from below), on the M1 path its own terrain uses without the HDR
// target (look and resources null, the scene copy as last frame's stand-in). Loaded after the 26.x shade_common, shade_look,
// shade_clouds, shade_m2, shade_dims and water.metal; ShadeTerrain's chunk fragment calls mm_water_sprite and mm_water.

// 1 still water, 2 flowing water, 0 neither: the atlas uv inside wp.still / wp.flow (as the 26.x terrain tells water apart)
static inline int mm_water_sprite(float2 uv, constant ShadeWaterParams &wp) {
	if (all(uv >= wp.still.xy) && all(uv <= wp.still.zw) && wp.still.z > wp.still.x) return 1;
	if (all(uv >= wp.flow.xy) && all(uv <= wp.flow.zw) && wp.flow.z > wp.flow.x) return 2;
	return 0;
}

// The water surface's radiance before air fog and exposure. p: camera-relative position; nFace: face normal toward the
// camera; uv: atlas uv; frag: the fragment's [[position]] (z: GL depth, 0 near); tint: the vertex colour (biome water colour).
static float3 mm_water(int sprite, float3 p, float3 nFace, float2 uv, float4 frag, half3 tint, half sky, half block, half shadow,
                       constant ShadeFrame &sf, constant ShadeWaterParams &wp, texture2d<half> lut, sampler lutS,
                       texture2d<half> scene, depth2d<float> depth, texture2d<half> waves, texture2d<float> hz) {
	float3 dpx = dfdx(p), dpy = dfdy(p);
	half3 n = half3(nFace);
	ShadeWaterIn wi = {};
	wi.p = p;
	wi.nFace = nFace;
	wi.footprint = max(length(dpx), length(dpy));
	wi.flowDir = sprite == 2 && n.y > 0.5h ? shadeWaterFlowDir(dpx, dpy, dfdx(uv), dfdy(uv)) : float2(0.0);
	wi.pixel = frag.xy;
	wi.depth = 1.0 - frag.z; // the 26.x reversed depth (the copy holds it so too: mm.m mm_water_capture)
	wi.tint = tint;
	wi.sky = sky;
	wi.shadow = shadow;
	wi.cave = half4(0.0h);
	wi.dxz = float4(dpx.xz, dpy.xz);
	wi.detail = float4(0.0);
	bool underBelow = SHADE_CAMERA_UNDERWATER(sf) && n.y < -0.5h;
	wi.lit = underBelow ? float3(0.0) : shadeLit(half3(1.0h), half3(0.0h, 1.0h, 0.0h), sky, block, shadow, false, false, sf);
	float ex = sf.time.z;
	wi.exposure = ex;
	wi.prevExposure = 0.0;
	wi.look = nullptr;
	wi.res = nullptr;
	wi.fog = SHADE_CAMERA_UNDERWATER(sf) ? shadeWaterDisplayRadiance(half3(sf.fogColor.rgb), ex) : float3(0.0);
	return shadeWaterSurface(wi, sf, wp, lut, lutS, scene, depth, scene, waves, hz);
}
