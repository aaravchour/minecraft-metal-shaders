// Copyright 2026 mcopt-shade contributors
//
// Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
// License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
// law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
// OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
// limitations under the License.
//
// 1.20.1: the sun's shadow casters (mm.m mm_shadow_render): the game's own chunk buffers (vanilla's BLOCK vertex format,
// 32 bytes) drawn again from the light into one cascade of the shadow map. The 26.x shadow.metal reads Sodium's compact
// vertices; this is the same pass over vanilla's: reversed depth, a per-vertex bias of one texel's depth, the cutout test
// against the block atlas (level 0, alpha 0.5) for leaves and plants.

#include <metal_stdlib>
using namespace metal;

struct BlockVertex { packed_float3 pos; uchar4 color; packed_float2 uv; short2 light; char4 normal; };
// per draw: the chunk's origin relative to the camera
struct CasterDraw { packed_float3 origin; float pad; };
struct CasterCascade { float4x4 viewProj; float depthBias; float pad0, pad1, pad2; };

struct CasterOut { float4 pos [[position]]; };
struct CasterCutoutOut { float4 pos [[position]]; float2 uv; };

static float4 casterClip(BlockVertex v, CasterDraw d, CasterCascade c) {
	float4 p = c.viewProj * float4(float3(v.pos) + float3(d.origin), 1.0);
	p.z -= c.depthBias * p.w;
	return p;
}

vertex CasterOut caster_vs(uint vid [[vertex_id]], const device BlockVertex *v [[buffer(0)]], constant CasterDraw &d [[buffer(1)]],
                           constant CasterCascade &c [[buffer(2)]]) {
	CasterOut o;
	o.pos = casterClip(v[vid], d, c);
	return o;
}

vertex CasterCutoutOut caster_cutout_vs(uint vid [[vertex_id]], const device BlockVertex *v [[buffer(0)]], constant CasterDraw &d [[buffer(1)]],
                                        constant CasterCascade &c [[buffer(2)]]) {
	CasterCutoutOut o;
	o.pos = casterClip(v[vid], d, c);
	o.uv = float2(v[vid].uv);
	return o;
}

fragment void caster_cutout_fs(CasterCutoutOut in [[stage_in]], texture2d<float> atlas [[texture(0)]], sampler s [[sampler(0)]]) {
	if (atlas.sample(s, in.uv, level(0.0)).w < 0.5) discard_fragment();
}
