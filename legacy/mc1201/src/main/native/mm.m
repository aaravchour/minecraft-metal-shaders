// Copyright 2026 mcopt-shade contributors
//
// Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
// License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
// law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
// OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
// limitations under the License.
//
// The 1.20.1 port's Metal side (Java side mcopt.legacy.Mm, driven by mcopt.legacy.MetalGL). Minecraft 1.20.1 renders through
// OpenGL; MetalGL replays its GlStateManager calls here. This file is a thin layer over the 26.x mod's own backend
// (metal/src/main/native/mcmetal.m, linked into the same dylib by build-native.sh): one Ctx and one Enc, so the 26.x shading
// modules (mcshade, mcshadow, mcclouds, mcwater, mcvl, mctaa, mc_fog, ...) work on the same device, command buffer and
// encoders as the game's own draws. Manual retain/release, like mcmetal.m: objects go out to Java retained (+1) and come
// back through mm_release. One context per game window, used only on the render thread.
//
// Orientation (mcmetal's): shaders flip clip-space y, so a texture's row 0 holds GL's bottom row, as in GL. Viewports,
// scissors, uploads and readbacks keep GL's coordinates; front faces are clockwise; only the present flips the image upright.
#import <Cocoa/Cocoa.h>
#import <Metal/Metal.h>
#import <QuartzCore/CAMetalLayer.h>
#include <string.h>
#include "mcmetal.h"

#define MM_FRAMES 3

// mcmetal.m
Ctx *mc_create(char *name, int nameCap, char *err, int errCap);
Enc *mc_enc_new(Ctx *ctx);
int mc_render_begin(Enc *enc, int count, id<MTLTexture> const *colors, const float *clears, id<MTLTexture> depth, int clearDepth,
	float depthValue, int width, int height);
id<MTLCommandBuffer> mc_enc_commit(Enc *enc);
void mc_layer_configure(Ctx *ctx, CAMetalLayer *layer, int width, int height, int vsync);
id<CAMetalDrawable> mc_layer_next(CAMetalLayer *layer);
void mc_present(Enc *enc, id<CAMetalDrawable> drawable, id<MTLTexture> src);
// mcshade.m (the 26.x shading's per-frame bindings and sky-view LUT)
typedef struct ShadeState ShadeState;
ShadeState *mc_shade_new(Ctx *ctx);
int mc_shade_lut_init(ShadeState *s, Ctx *ctx, const char *source, int width, int height, char *err, int errCap);
void mc_shade_lut_render(Enc *enc, ShadeState *s);
void mc_shade_set(id<MTLBuffer> frame, uint64_t offset, id<MTLTexture> shadow, id<MTLSamplerState> sampler);
int mc_shade_bind_render(id<MTLRenderCommandEncoder> r);
id<MTLTexture> mc_shade_dummy_shadow(ShadeState *s);
id<MTLSamplerState> mc_shade_compare_sampler(ShadeState *s);

// A view over GLFW's OpenGL view that shows the Metal layer and lets every mouse event through to the view below.
@interface MMView : NSView
@end
@implementation MMView
- (BOOL)wantsUpdateLayer { return YES; }
- (CALayer *)makeBackingLayer { return [CAMetalLayer layer]; }
- (NSView *)hitTest:(NSPoint)point { return nil; }
- (BOOL)acceptsFirstResponder { return NO; }
@end

typedef struct {
	Ctx *mc;
	Enc *enc;
	MMView *view;
	CAMetalLayer *layer;
	dispatch_semaphore_t frames;
	int frameOpen, vsync;
	char name[128];
	// the 26.x shading (mm_shade_*): its state, a ring of ShadeFrame buffers (one per frame in flight) and the sky pass
	ShadeState *shade;
	id<MTLBuffer> shadeFrames[MM_FRAMES];
	int shadeSlot;
	id<MTLLibrary> skyLib;
	id<MTLRenderPipelineState> skyPso[2];  // without, with a depth attachment
	// the sun's shadow map (mm_shadow_*): two cascades of the game's chunks from the light
	id<MTLTexture> shadowMap;
	id<MTLSamplerState> shadowCompare, shadowAtlas;
	id<MTLDepthStencilState> shadowDepth;
	id<MTLRenderPipelineState> casterSolid, casterCutout;
	id<MTLBuffer> quadIndices;
	int shadowRes;
	// the 26.x water's inputs (mm_water_*): the opaque scene and its depth (26.x reversed: 1 - GL's) copied at the switch to
	// translucent terrain, 1x1 stand-ins, and water.metal's ShadeWaterParams (176 bytes; state.x = copies valid this frame)
	id<MTLTexture> sceneCopy, depthCopy, dummyColor, dummyDepth, dummyHz;
	id<MTLRenderPipelineState> flipPso;
	id<MTLDepthStencilState> depthAlways;
	float waterParams[44];
	int waterValid;
	// the 26.x volumetric clouds (mm_clouds_*, mcclouds.m): their state, this frame's outputs once rendered, and a ring of
	// ShadeLook buffers (shade_look.metal, the clouds' fields packed by Java) bound at buffer 17 with the shading
	void *clouds;
	id<MTLTexture> cloudScreen, cloudShadow;
	int cloudsValid;
	id<MTLBuffer> looks[MM_FRAMES];
	// the 26.x M2 globals the shared passes bind (mc_shade_set_m2): this frame's ShadeLook above and a zero ShadeGpu
	id<MTLBuffer> gpuZero;
	// the 26.x volumetric light (mm_vl_*, mcvl.m, its LDR path) and the reversed depth it reads (mm_vl_render)
	void *vl;
	id<MTLTexture> vlDepth;
	// the Nether's and the End's tileable noise (shade_dims.metal shadeDimsNoise reads its alpha), baked once (sky.metal mm_noise_fs)
	id<MTLTexture> dimsNoise;
} MM;

static void copyErr(NSError *e, char *err, int len) {
	if (err && len > 0) {
		const char *m = e ? [[e localizedDescription] UTF8String] : "unknown error";
		strncpy(err, m, (size_t) len - 1);
		err[len - 1] = 0;
	}
}

void *mm_init(void *nswindow, int vsync, char *err, int errLen) {
	@autoreleasepool {
		MM *c = calloc(1, sizeof(MM));
		c->mc = mc_create(c->name, sizeof c->name, err, errLen);
		if (!c->mc) { free(c); return NULL; }
		c->enc = mc_enc_new(c->mc);
		c->frames = dispatch_semaphore_create(MM_FRAMES);
		c->vsync = vsync;
		NSWindow *window = (NSWindow *) nswindow;
		NSView *content = [window contentView];
		MMView *view = [[MMView alloc] initWithFrame:[content bounds]];
		[view setWantsLayer:YES];
		[view setAutoresizingMask:NSViewWidthSizable | NSViewHeightSizable];
		CAMetalLayer *layer = (CAMetalLayer *) [view layer];
		layer.device = c->mc->device;
		layer.pixelFormat = MTLPixelFormatBGRA8Unorm;
		layer.framebufferOnly = YES;
		layer.displaySyncEnabled = vsync ? YES : NO;
		layer.contentsScale = [window backingScaleFactor];
		layer.opaque = YES;
		[content addSubview:view];
		c->view = view;
		c->layer = [layer retain];
		return c;
	}
}

const char *mm_device_name(MM *c) { return c->name; }
void *mm_ctx(MM *c) { return c->mc; }  // for the 26.x shading modules (mc_shade_*, mc_shadow_*, ...)
void *mm_enc(MM *c) { return c->enc; }
void *mm_device(MM *c) { return c->mc->device; }

void mm_set_vsync(MM *c, int vsync) {
	c->vsync = vsync;
	c->layer.displaySyncEnabled = vsync ? YES : NO;
}

void mm_release(void *obj) {
	if (obj) [(id) obj release];
}

void *mm_buffer_new(MM *c, long size) {
	return [c->mc->device newBufferWithLength:(NSUInteger) (size > 0 ? size : 4) options:MTLResourceStorageModeShared];
}

void *mm_buffer_contents(void *buf) {
	return [(id<MTLBuffer>) buf contents];
}

// fmt: 0 RGBA8Unorm, 1 R8Unorm, 2 RG8Unorm, 3 Depth32Float, 4 RGBA16Float (the shaded world's HDR target)
static MTLPixelFormat pixelFormat(int fmt) {
	switch (fmt) {
		case 1: return MTLPixelFormatR8Unorm;
		case 2: return MTLPixelFormatRG8Unorm;
		case 3: return MTLPixelFormatDepth32Float;
		case 4: return MTLPixelFormatRGBA16Float;
		default: return MTLPixelFormatRGBA8Unorm;
	}
}

void *mm_texture_new(MM *c, int fmt, int w, int h, int mips) {
	MTLTextureDescriptor *d = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:pixelFormat(fmt)
		width:(NSUInteger) (w > 0 ? w : 1) height:(NSUInteger) (h > 0 ? h : 1) mipmapped:NO];
	d.mipmapLevelCount = (NSUInteger) (mips > 0 ? mips : 1);
	d.usage = MTLTextureUsageShaderRead | MTLTextureUsageRenderTarget;
	d.storageMode = MTLStorageModePrivate;
	return [c->mc->device newTextureWithDescriptor:d];
}

// filters 0 nearest 1 linear; mip -1 none 0 nearest 1 linear; wrap 0 repeat 1 clamp 2 mirrored repeat
static MTLSamplerAddressMode wrapMode(int w) {
	return w == 1 ? MTLSamplerAddressModeClampToEdge : w == 2 ? MTLSamplerAddressModeMirrorRepeat : MTLSamplerAddressModeRepeat;
}

void *mm_sampler_new(MM *c, int minF, int magF, int mip, int wrapS, int wrapT, float minLod, float maxLod) {
	MTLSamplerDescriptor *d = [[MTLSamplerDescriptor new] autorelease];
	d.minFilter = minF ? MTLSamplerMinMagFilterLinear : MTLSamplerMinMagFilterNearest;
	d.magFilter = magF ? MTLSamplerMinMagFilterLinear : MTLSamplerMinMagFilterNearest;
	d.mipFilter = mip < 0 ? MTLSamplerMipFilterNotMipmapped : mip ? MTLSamplerMipFilterLinear : MTLSamplerMipFilterNearest;
	d.sAddressMode = wrapMode(wrapS);
	d.tAddressMode = wrapMode(wrapT);
	d.lodMinClamp = minLod;
	d.lodMaxClamp = maxLod;
	return [c->mc->device newSamplerStateWithDescriptor:d];
}

// compare: a GL depth function minus GL_NEVER (0 never, 1 less, 2 equal, 3 lequal, 4 greater, 5 notequal, 6 gequal, 7 always)
static MTLCompareFunction compareFn(int f) {
	switch (f) {
		case 0: return MTLCompareFunctionNever;
		case 1: return MTLCompareFunctionLess;
		case 2: return MTLCompareFunctionEqual;
		case 3: return MTLCompareFunctionLessEqual;
		case 4: return MTLCompareFunctionGreater;
		case 5: return MTLCompareFunctionNotEqual;
		case 6: return MTLCompareFunctionGreaterEqual;
		default: return MTLCompareFunctionAlways;
	}
}

void *mm_depth_state_new(MM *c, int compare, int write) {
	MTLDepthStencilDescriptor *d = [[MTLDepthStencilDescriptor new] autorelease];
	d.depthCompareFunction = compareFn(compare);
	d.depthWriteEnabled = write ? YES : NO;
	return [c->mc->device newDepthStencilStateWithDescriptor:d];
}

void *mm_library_new(MM *c, const char *src, char *err, int errLen) {
	@autoreleasepool {
		NSError *e = nil;
		MTLCompileOptions *o = [[MTLCompileOptions new] autorelease];
		o.languageVersion = MTLLanguageVersion3_0;
		id<MTLLibrary> lib = [c->mc->device newLibraryWithSource:@(src) options:o error:&e];
		if (!lib) { copyErr(e, err, errLen); return NULL; }
		return lib;
	}
}

void *mm_function(void *lib, const char *name) {
	return [(id<MTLLibrary>) lib newFunctionWithName:@(name)];
}

// Blend factors and operations arrive as MTLBlendFactor / MTLBlendOperation values (Java maps GL's).
// attrs: nAttr x {location, MTLVertexFormat, offset, bufferIndex}; layouts: nLayouts x {bufferIndex, stride, step (0 per vertex,
// 1 constant)}; blend: {enabled, srcRGB, dstRGB, srcA, dstA, opRGB, opA, writeMask}; colorFmt / depthFmt -1 = none.
void *mm_pipeline_new(MM *c, void *vfn, void *ffn, int nAttr, const int *attrs, int nLayouts, const int *layouts,
                      int colorFmt, int depthFmt, const int *blend, char *err, int errLen) {
	@autoreleasepool {
		MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
		pd.vertexFunction = (id<MTLFunction>) vfn;
		pd.fragmentFunction = (id<MTLFunction>) ffn;
		MTLVertexDescriptor *vd = [MTLVertexDescriptor vertexDescriptor];
		for (int i = 0; i < nAttr; i++) {
			const int *a = attrs + i * 4;
			vd.attributes[a[0]].format = (MTLVertexFormat) a[1];
			vd.attributes[a[0]].offset = (NSUInteger) a[2];
			vd.attributes[a[0]].bufferIndex = (NSUInteger) a[3];
		}
		for (int i = 0; i < nLayouts; i++) {
			const int *l = layouts + i * 3;
			vd.layouts[l[0]].stride = (NSUInteger) l[1];
			if (l[2] == 1) {
				vd.layouts[l[0]].stepFunction = MTLVertexStepFunctionConstant;
				vd.layouts[l[0]].stepRate = 0;
			} else {
				vd.layouts[l[0]].stepFunction = MTLVertexStepFunctionPerVertex;
			}
		}
		pd.vertexDescriptor = vd;
		if (colorFmt >= 0) {
			MTLRenderPipelineColorAttachmentDescriptor *ca = pd.colorAttachments[0];
			ca.pixelFormat = pixelFormat(colorFmt);
			ca.blendingEnabled = blend[0] ? YES : NO;
			ca.sourceRGBBlendFactor = (MTLBlendFactor) blend[1];
			ca.destinationRGBBlendFactor = (MTLBlendFactor) blend[2];
			ca.sourceAlphaBlendFactor = (MTLBlendFactor) blend[3];
			ca.destinationAlphaBlendFactor = (MTLBlendFactor) blend[4];
			ca.rgbBlendOperation = (MTLBlendOperation) blend[5];
			ca.alphaBlendOperation = (MTLBlendOperation) blend[6];
			ca.writeMask = (MTLColorWriteMask) blend[7];
		}
		if (depthFmt >= 0) pd.depthAttachmentPixelFormat = pixelFormat(depthFmt);
		NSError *e = nil;
		id<MTLRenderPipelineState> pso = [c->mc->device newRenderPipelineStateWithDescriptor:pd error:&e];
		if (!pso) { copyErr(e, err, errLen); return NULL; }
		return pso;
	}
}

// Waits until fewer than MM_FRAMES frames are in flight. 1 if a frame was opened.
int mm_begin_frame(MM *c) {
	if (c->frameOpen) return 0;
	dispatch_semaphore_wait(c->frames, DISPATCH_TIME_FOREVER);
	c->frameOpen = 1;
	return 1;
}

// load: 0 load, 1 clear, 2 don't care. Same attachments and no clear: mcmetal keeps the open encoder going.
void mm_pass_begin(MM *c, void *color, void *depth, int colorLoad, float r, float g, float b, float a, int depthLoad, float clearDepth) {
	mc_frame_cmd(c->enc);  // ends any open encoder
	if (!color && !depth) return;
	id<MTLTexture> colors[1] = {(id<MTLTexture>) color};
	float clears[5] = {(float) colorLoad, r, g, b, a};
	id<MTLTexture> d = (id<MTLTexture>) depth;
	id<MTLTexture> size = color ? colors[0] : d;
	mc_render_begin(c->enc, color ? 1 : 0, colors, clears, d, depthLoad == 1, clearDepth, (int) size.width, (int) size.height);
}

void mm_pass_end(MM *c) {
	mc_frame_cmd(c->enc);
}

// cull 0 none 1 back 2 front; fill 0 fill 1 lines. The caller clamps the scissor to the attachment.
void mm_set_state(MM *c, void *pso, void *dss, int cull, int fill, float biasUnits, float biasSlope,
                  int vx, int vy, int vw, int vh, int sx, int sy, int sw, int sh) {
	id<MTLRenderCommandEncoder> r = c->enc->render;
	if (!r) return;
	[r setRenderPipelineState:(id<MTLRenderPipelineState>) pso];
	[r setDepthStencilState:(id<MTLDepthStencilState>) dss];
	[r setCullMode:cull == 1 ? MTLCullModeBack : cull == 2 ? MTLCullModeFront : MTLCullModeNone];
	[r setTriangleFillMode:fill ? MTLTriangleFillModeLines : MTLTriangleFillModeFill];
	[r setDepthBias:biasUnits slopeScale:biasSlope clamp:0.0f];
	MTLViewport v = {(double) vx, (double) vy, (double) vw, (double) vh, 0.0, 1.0};
	[r setViewport:v];
	MTLScissorRect s = {(NSUInteger) sx, (NSUInteger) sy, (NSUInteger) sw, (NSUInteger) sh};
	[r setScissorRect:s];
}

void mm_set_bytes(MM *c, int stage, const void *p, int len, int index) {
	id<MTLRenderCommandEncoder> r = c->enc->render;
	if (!r) return;
	if (stage == 0) [r setVertexBytes:p length:(NSUInteger) len atIndex:(NSUInteger) index];
	else [r setFragmentBytes:p length:(NSUInteger) len atIndex:(NSUInteger) index];
}

void mm_set_buf(MM *c, int stage, void *buf, long off, int index) {
	id<MTLRenderCommandEncoder> r = c->enc->render;
	if (!r) return;
	if (stage == 0) [r setVertexBuffer:(id<MTLBuffer>) buf offset:(NSUInteger) off atIndex:(NSUInteger) index];
	else [r setFragmentBuffer:(id<MTLBuffer>) buf offset:(NSUInteger) off atIndex:(NSUInteger) index];
}

void mm_set_tex(MM *c, int stage, void *tex, void *sampler, int texIndex, int samplerIndex) {
	id<MTLRenderCommandEncoder> r = c->enc->render;
	if (!r) return;
	if (stage == 0) {
		if (texIndex >= 0) [r setVertexTexture:(id<MTLTexture>) tex atIndex:(NSUInteger) texIndex];
		if (sampler && samplerIndex >= 0) [r setVertexSamplerState:(id<MTLSamplerState>) sampler atIndex:(NSUInteger) samplerIndex];
	} else {
		if (texIndex >= 0) [r setFragmentTexture:(id<MTLTexture>) tex atIndex:(NSUInteger) texIndex];
		if (sampler && samplerIndex >= 0) [r setFragmentSamplerState:(id<MTLSamplerState>) sampler atIndex:(NSUInteger) samplerIndex];
	}
}

// prim: MTLPrimitiveType (0 point, 1 line, 2 line strip, 3 triangle, 4 triangle strip)
void mm_draw_indexed(MM *c, int prim, int count, int type32, void *ibuf, long ioff) {
	id<MTLRenderCommandEncoder> r = c->enc->render;
	if (!r || count <= 0) return;
	[r drawIndexedPrimitives:(MTLPrimitiveType) prim indexCount:(NSUInteger) count
		indexType:type32 ? MTLIndexTypeUInt32 : MTLIndexTypeUInt16 indexBuffer:(id<MTLBuffer>) ibuf indexBufferOffset:(NSUInteger) ioff];
}

void mm_copy_buf_to_tex(MM *c, void *buf, long off, int rowBytes, void *tex, int level, int x, int y, int w, int h) {
	if (w <= 0 || h <= 0) return;
	[mc_blit(c->enc) copyFromBuffer:(id<MTLBuffer>) buf sourceOffset:(NSUInteger) off sourceBytesPerRow:(NSUInteger) rowBytes
		sourceBytesPerImage:(NSUInteger) rowBytes * (NSUInteger) h sourceSize:MTLSizeMake((NSUInteger) w, (NSUInteger) h, 1)
		toTexture:(id<MTLTexture>) tex destinationSlice:0 destinationLevel:(NSUInteger) level
		destinationOrigin:MTLOriginMake((NSUInteger) x, (NSUInteger) y, 0)];
}

void mm_copy_tex(MM *c, void *src, int slevel, int sx, int sy, void *dst, int dlevel, int dx, int dy, int w, int h) {
	if (w <= 0 || h <= 0) return;
	[mc_blit(c->enc) copyFromTexture:(id<MTLTexture>) src sourceSlice:0 sourceLevel:(NSUInteger) slevel
		sourceOrigin:MTLOriginMake((NSUInteger) sx, (NSUInteger) sy, 0) sourceSize:MTLSizeMake((NSUInteger) w, (NSUInteger) h, 1)
		toTexture:(id<MTLTexture>) dst destinationSlice:0 destinationLevel:(NSUInteger) dlevel
		destinationOrigin:MTLOriginMake((NSUInteger) dx, (NSUInteger) dy, 0)];
}

void mm_copy_tex_to_buf(MM *c, void *tex, int level, int x, int y, int w, int h, void *buf, long off, int rowBytes) {
	if (w <= 0 || h <= 0) return;
	[mc_blit(c->enc) copyFromTexture:(id<MTLTexture>) tex sourceSlice:0 sourceLevel:(NSUInteger) level
		sourceOrigin:MTLOriginMake((NSUInteger) x, (NSUInteger) y, 0) sourceSize:MTLSizeMake((NSUInteger) w, (NSUInteger) h, 1)
		toBuffer:(id<MTLBuffer>) buf destinationOffset:(NSUInteger) off destinationBytesPerRow:(NSUInteger) rowBytes
		destinationBytesPerImage:(NSUInteger) rowBytes * (NSUInteger) h];
}

// Commits what was recorded and waits for it (readbacks). The frame stays open.
void mm_flush_wait(MM *c) {
	if (!c->enc->cmd && !c->enc->pre) return;
	id<MTLCommandBuffer> cmd = [mc_enc_commit(c->enc) retain];
	[cmd waitUntilCompleted];
	[cmd release];
}

// Draws the screen texture into the next drawable (upright), presents it and closes the frame. 1 if a drawable was shown.
int mm_present(MM *c, void *screen, int w, int h) {
	@autoreleasepool {
		if (w > 0 && h > 0) mc_layer_configure(c->mc, c->layer, w, h, c->vsync);
		int shown = 0;
		id<CAMetalDrawable> drawable = screen ? mc_layer_next(c->layer) : nil;
		if (drawable) {
			mc_present(c->enc, drawable, (id<MTLTexture>) screen);
			[drawable release];
			shown = 1;
		}
		id<MTLCommandBuffer> cmd = mc_frame_cmd(c->enc);
		dispatch_semaphore_t sem = c->frames;
		[cmd addCompletedHandler:^(id<MTLCommandBuffer> b) { dispatch_semaphore_signal(sem); }];
		mc_enc_commit(c->enc);
		c->frameOpen = 0;
		return shown;
	}
}

// mcclouds.m (its CloudState as an opaque pointer here)
void *mc_clouds_new(Ctx *ctx, const char *source, char *err, int errCap);
int mc_clouds_size(void *s, Ctx *ctx, int hw, int hh, int mw, int mh, int dw, int dh);
void mc_clouds_render(Enc *enc, void *s, const void *params, int bytes, int flags);
void mc_clouds_outputs(void *s, id<MTLTexture> *out);
// mcshade.m (M2 globals) and mcvl.m (its VlState as an opaque pointer here)
void mc_shade_set_m2(Ctx *ctx, id<MTLBuffer> look, uint64_t lookOff, id<MTLBuffer> gpu);
void *mc_vl_new(Ctx *ctx, const char *source, int flags, char *err, int errCap);
int mc_vl_render(Enc *enc, void *s, id<MTLTexture> color, id<MTLTexture> depth, const void *params, int paramBytes, int vlWidth,
	int vlHeight, int liveW, int liveH, int flags, char *err, int errCap);

static id<MTLTexture> newTex(id<MTLDevice> dev, MTLPixelFormat f, NSUInteger w, NSUInteger h, MTLTextureUsage usage);

// ---- the 26.x shading (mcshade.m) ------------------------------------------------------------------------------------------
#define SHADE_FRAME_SIZE 1024  // struct ShadeFrame, shade_common.metal
#define SHADE_LUT_W 128
#define SHADE_LUT_H 80
#define SHADE_LOOK_SIZE 1280  // struct ShadeLook, shade_look.metal (the 26.x Balanced size)

// lutSource: shade_common.metal + the LUT pass (shade_lut_vs/fs); skySource: shade_common.metal + mm_sky_vs/fs. 0 on success.
int mm_shade_init(MM *c, const char *lutSource, const char *skySource, char *err, int errLen) {
	@autoreleasepool {
		if (!c->shade) c->shade = mc_shade_new(c->mc);
		if (mc_shade_lut_init(c->shade, c->mc, lutSource, SHADE_LUT_W, SHADE_LUT_H, err, errLen) != 0) return -1;
		for (int i = 0; i < MM_FRAMES; i++) {
			if (!c->shadeFrames[i]) c->shadeFrames[i] = [c->mc->device newBufferWithLength:SHADE_FRAME_SIZE options:MTLResourceStorageModeShared];
			if (!c->looks[i]) c->looks[i] = [c->mc->device newBufferWithLength:SHADE_LOOK_SIZE options:MTLResourceStorageModeShared]; // zero: no clouds
		}
		if (!c->dummyColor) c->dummyColor = newTex(c->mc->device, MTLPixelFormatRGBA8Unorm, 1, 1, MTLTextureUsageShaderRead);
		if (!c->gpuZero) c->gpuZero = [c->mc->device newBufferWithLength:512 options:MTLResourceStorageModeShared]; // struct ShadeGpu
		mc_shade_set_m2(c->mc, c->looks[c->shadeSlot], 0, c->gpuZero);
		NSError *e = nil;
		MTLCompileOptions *o = [[MTLCompileOptions new] autorelease];
		o.languageVersion = MTLLanguageVersion3_0;
		[c->skyLib release];
		c->skyLib = [c->mc->device newLibraryWithSource:@(skySource) options:o error:&e];
		if (!c->skyLib) { copyErr(e, err, errLen); return -1; }
		for (int d = 0; d < 2; d++) {
			MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
			pd.vertexFunction = [[c->skyLib newFunctionWithName:@"mm_sky_vs"] autorelease];
			pd.fragmentFunction = [[c->skyLib newFunctionWithName:@"mm_sky_fs"] autorelease];
			pd.colorAttachments[0].pixelFormat = MTLPixelFormatRGBA8Unorm;
			if (d) pd.depthAttachmentPixelFormat = MTLPixelFormatDepth32Float;
			[c->skyPso[d] release];
			c->skyPso[d] = [c->mc->device newRenderPipelineStateWithDescriptor:pd error:&e];
			if (!c->skyPso[d]) { copyErr(e, err, errLen); return -1; }
		}
		if (!c->dimsNoise) { // 1024 x 512, as the 26.x Milky Way bake that carries it
			MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
			pd.vertexFunction = [[c->skyLib newFunctionWithName:@"mm_sky_vs"] autorelease];
			pd.fragmentFunction = [[c->skyLib newFunctionWithName:@"mm_noise_fs"] autorelease];
			pd.colorAttachments[0].pixelFormat = MTLPixelFormatRGBA16Float;
			id<MTLRenderPipelineState> pso = [[c->mc->device newRenderPipelineStateWithDescriptor:pd error:&e] autorelease];
			if (!pso) { copyErr(e, err, errLen); return -1; }
			MTLTextureDescriptor *td = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatRGBA16Float width:1024 height:512 mipmapped:NO];
			td.storageMode = MTLStorageModePrivate;
			td.usage = MTLTextureUsageShaderRead | MTLTextureUsageRenderTarget;
			c->dimsNoise = [c->mc->device newTextureWithDescriptor:td];
			c->dimsNoise.label = @"mcopt dims: noise";
			id<MTLCommandBuffer> cb = [c->mc->queue commandBuffer];
			MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
			rp.colorAttachments[0].texture = c->dimsNoise;
			rp.colorAttachments[0].loadAction = MTLLoadActionDontCare;
			rp.colorAttachments[0].storeAction = MTLStoreActionStore;
			id<MTLRenderCommandEncoder> r = [cb renderCommandEncoderWithDescriptor:rp];
			[r setRenderPipelineState:pso];
			[r drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
			[r endEncoding];
			[cb commit];
			[cb waitUntilCompleted];
		}
		return 0;
	}
}

// The next frame's ShadeFrame buffer (SHADE_FRAME_SIZE bytes to pack), made current for every shaded binding from now on.
// Safe to overwrite: mm_begin_frame waited for the frame that used it last.
void *mm_shade_frame(MM *c) {
	if (!c->shade) return NULL;
	c->shadeSlot = (c->shadeSlot + 1) % MM_FRAMES;
	c->waterValid = 0; // last frame's copies are stale
	c->cloudsValid = 0;
	memset(c->looks[c->shadeSlot].contents, 0, SHADE_LOOK_SIZE);
	mc_shade_set_m2(c->mc, c->looks[c->shadeSlot], 0, c->gpuZero); // bound at 17 (and ShadeGpu 18, ShadeResources 19) from now on
	id<MTLBuffer> b = c->shadeFrames[c->shadeSlot];
	if (c->shadowMap) mc_shade_set(b, 0, c->shadowMap, c->shadowCompare);
	else mc_shade_set(b, 0, mc_shade_dummy_shadow(c->shade), mc_shade_compare_sampler(c->shade));
	return b.contents;
}

// The sky-view LUT for the frame just packed (its own pass: call outside a render pass).
void mm_shade_lut(MM *c) {
	if (c->shade) mc_shade_lut_render(c->enc, c->shade);
}

// This frame's ShadeLook buffer (SHADE_LOOK_SIZE bytes, zeroed by mm_shade_frame): the clouds' fields, packed by Java.
void *mm_look(MM *c) {
	return c->looks[c->shadeSlot] ? c->looks[c->shadeSlot].contents : NULL;
}

// The clouds' inputs to a shaded draw: ShadeLook (buffer 17), their screen history (texture 22) and shadow map (23); and the
// dimensions' noise (24).
static void bindClouds(MM *c, id<MTLRenderCommandEncoder> r) {
	if (!c->looks[c->shadeSlot]) return;
	[r setFragmentBuffer:c->looks[c->shadeSlot] offset:0 atIndex:17];
	int valid = c->cloudsValid && c->cloudScreen && c->cloudShadow;
	[r setFragmentTexture:valid ? c->cloudScreen : c->dummyColor atIndex:22];
	[r setFragmentTexture:valid ? c->cloudShadow : c->dummyColor atIndex:23];
	if (c->dimsNoise) [r setFragmentTexture:c->dimsNoise atIndex:24]; // the Nether's and the End's noise (shadeDimsNoise)
}

// Binds the frame, the LUT and the shadow map to the open render encoder (buffer 16, textures 16-17, samplers 12-13).
void mm_shade_bind(MM *c) {
	id<MTLRenderCommandEncoder> r = c->enc->render;
	if (!c->shade || !r) return;
	mc_shade_bind_render(r);
	bindClouds(c, r);
	if (c->dummyColor) { // the water's inputs (water.metal): copies only once this frame's exist
		int valid = c->waterValid && c->sceneCopy && c->depthCopy;
		c->waterParams[8] = valid ? 1.0f : 0.0f;
		[r setFragmentTexture:valid ? c->sceneCopy : c->dummyColor atIndex:18];
		[r setFragmentTexture:valid ? c->depthCopy : c->dummyDepth atIndex:19];
		[r setFragmentTexture:c->dummyColor atIndex:20];
		[r setFragmentTexture:c->dummyHz atIndex:21];
		[r setFragmentBytes:c->waterParams length:sizeof c->waterParams atIndex:23];
	}
}

// The atmosphere over the whole open pass (an RGBA8 target, with or without depth: depth neither tested nor written).
void mm_shade_sky(MM *c) {
	id<MTLRenderCommandEncoder> r = c->enc->render;
	if (!c->shade || !r || !c->skyPso[0]) return;
	[r setRenderPipelineState:c->skyPso[c->enc->depth ? 1 : 0]];
	[r setDepthStencilState:c->mc->depthKeep];
	[r setCullMode:MTLCullModeNone];
	[r setTriangleFillMode:MTLTriangleFillModeFill];
	[r setViewport:(MTLViewport) {0, 0, c->enc->width, c->enc->height, 0, 1}];
	[r setScissorRect:(MTLScissorRect) {0, 0, (NSUInteger) c->enc->width, (NSUInteger) c->enc->height}];
	mc_shade_bind_render(r);
	bindClouds(c, r);
	[r drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
}

// ---- the 26.x volumetric light (mcvl.m, M1's LDR composite) -----------------------------------------------------------------
// source: the 26.x prelude + vl.metal. 0 on success.
int mm_vl_init(MM *c, const char *source, char *err, int errLen) {
	if (!c->shade || !c->flipPso) {
		snprintf(err, (size_t) errLen, "needs the shading and the depth flip (mm_water_init)");
		return -1;
	}
	c->vl = mc_vl_new(c->mc, source, 0, err, errLen);
	return c->vl ? 0 : -1;
}

static void flipDepth(MM *c, id<MTLTexture> depth, id<MTLTexture> *into, NSString *label);

// One frame of light shafts onto colorTex (the world's RGBA8 target, read and written in place) from depthTex (its GL depth,
// flipped here to the 26.x reversed depth); params: VlParams. Between passes. 0, or -1 with err.
int mm_vl_render(MM *c, void *colorTex, void *depthTex, const void *params, int bytes, int vw, int vh, int lw, int lh, int flags, char *err,
	int errLen) {
	id<MTLTexture> color = (id<MTLTexture>) colorTex, depth = (id<MTLTexture>) depthTex;
	if (!c->vl || !color || !depth || depth.pixelFormat != MTLPixelFormatDepth32Float) return 0;
	@autoreleasepool {
		flipDepth(c, depth, &c->vlDepth, @"mcopt vl: depth (reversed)");
		return mc_vl_render(c->enc, c->vl, color, c->vlDepth, params, bytes, vw, vh, lw, lh, flags, err, errLen);
	}
}

// ---- the 26.x volumetric clouds (mcclouds.m) --------------------------------------------------------------------------------
// source: the 26.x prelude (shade_look, shade_common, shade_clouds, shade_m2, shade_dims) + clouds.metal. 0 on success.
int mm_clouds_init(MM *c, const char *source, char *err, int errLen) {
	if (!c->shade) return -1;
	c->clouds = mc_clouds_new(c->mc, source, err, errLen);
	return c->clouds ? 0 : -1;
}

// The history (hw x hh), march (mw x mh) and dome (dw x dh) sizes; 1 if the targets were remade (the history starts over).
int mm_clouds_size(MM *c, int hw, int hh, int mw, int mh, int dw, int dh) {
	return c->clouds ? mc_clouds_size(c->clouds, c->mc, hw, hh, mw, mh, dw, dh) : 0;
}

// This frame's cloud passes (CloudParams at params, mc_clouds_render's flags), after the frame and its LUT; outside a pass.
void mm_clouds_render(MM *c, const void *params, int bytes, int flags) {
	if (!c->clouds) return;
	mc_clouds_render(c->enc, c->clouds, params, bytes, flags);
	id<MTLTexture> out[3] = {nil, nil, nil};
	mc_clouds_outputs(c->clouds, out);
	c->cloudShadow = out[0];
	c->cloudScreen = out[2];
	c->cloudsValid = 1;
}

// ---- the sun's shadow map ---------------------------------------------------------------------------------------------------
// A Depth32Float 2D array (one slice per cascade, reversed depth: cleared to 0, nearer the light is larger), bound for the
// shaded draws at texture 16 / sampler 12 (mm_shade_frame), and the caster pipelines (resources/mcopt/legacy/shadow.metal).
#define SHADOW_CASCADES 2
#define QUADS_PER_DRAW 16384  // the quad index buffer's length; longer chunks are drawn in parts
#define CASTER_BYTES 40       // per draw (Java Shadow1201): MTLBuffer (8), byte offset (8), quads (4), kind (4: 0 solid, 1 cutout), origin (12), pad (4)

int mm_shadow_init(MM *c, const char *source, int resolution, char *err, int errLen) {
	@autoreleasepool {
		id<MTLDevice> dev = c->mc->device;
		NSError *e = nil;
		MTLCompileOptions *o = [[MTLCompileOptions new] autorelease];
		o.languageVersion = MTLLanguageVersion3_0;
		id<MTLLibrary> lib = [[dev newLibraryWithSource:@(source) options:o error:&e] autorelease];
		if (!lib) { copyErr(e, err, errLen); return -1; }
		for (int k = 0; k < 2; k++) {
			MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
			pd.vertexFunction = [[lib newFunctionWithName:k ? @"caster_cutout_vs" : @"caster_vs"] autorelease];
			if (k) pd.fragmentFunction = [[lib newFunctionWithName:@"caster_cutout_fs"] autorelease];
			pd.depthAttachmentPixelFormat = MTLPixelFormatDepth32Float;
			pd.inputPrimitiveTopology = MTLPrimitiveTopologyClassTriangle;
			id<MTLRenderPipelineState> pso = [dev newRenderPipelineStateWithDescriptor:pd error:&e];
			if (!pso) { copyErr(e, err, errLen); return -1; }
			if (k) c->casterCutout = pso; else c->casterSolid = pso;
		}
		MTLTextureDescriptor *td = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:MTLPixelFormatDepth32Float
			width:(NSUInteger) resolution height:(NSUInteger) resolution mipmapped:NO];
		td.textureType = MTLTextureType2DArray;
		td.arrayLength = SHADOW_CASCADES;
		td.usage = MTLTextureUsageRenderTarget | MTLTextureUsageShaderRead;
		td.storageMode = MTLStorageModePrivate;
		c->shadowMap = [dev newTextureWithDescriptor:td];
		c->shadowMap.label = @"mcopt shadow map";
		MTLSamplerDescriptor *sd = [[MTLSamplerDescriptor new] autorelease];
		sd.minFilter = sd.magFilter = MTLSamplerMinMagFilterLinear;
		sd.sAddressMode = sd.tAddressMode = MTLSamplerAddressModeClampToEdge;
		sd.compareFunction = MTLCompareFunctionGreaterEqual;  // lit when receiver depth >= caster depth (reversed)
		c->shadowCompare = [dev newSamplerStateWithDescriptor:sd];
		MTLSamplerDescriptor *ad = [[MTLSamplerDescriptor new] autorelease];
		ad.minFilter = ad.magFilter = MTLSamplerMinMagFilterNearest;
		ad.sAddressMode = ad.tAddressMode = MTLSamplerAddressModeRepeat;
		c->shadowAtlas = [dev newSamplerStateWithDescriptor:ad];
		MTLDepthStencilDescriptor *dd = [[MTLDepthStencilDescriptor new] autorelease];
		dd.depthCompareFunction = MTLCompareFunctionGreater;
		dd.depthWriteEnabled = YES;
		c->shadowDepth = [dev newDepthStencilStateWithDescriptor:dd];
		c->quadIndices = [dev newBufferWithLength:QUADS_PER_DRAW * 6 * 4 options:MTLResourceStorageModeShared];
		uint32_t *q = (uint32_t *) c->quadIndices.contents;
		for (uint32_t i = 0; i < QUADS_PER_DRAW; i++) {
			uint32_t b = i * 4;
			q[i * 6] = b; q[i * 6 + 1] = b + 1; q[i * 6 + 2] = b + 2;
			q[i * 6 + 3] = b + 2; q[i * 6 + 4] = b + 3; q[i * 6 + 5] = b;
		}
		c->shadowRes = resolution;
		if (!c->shadowMap || !c->shadowCompare || !c->shadowDepth || !c->quadIndices) {
			snprintf(err, (size_t) errLen, "shadow map resources");
			return -1;
		}
		return 0;
	}
}

// One cascade: cascade = {float4x4 viewProj, float depthBias, pad[3]} (80 bytes), draws = CASTER_BYTES each. Its own render
// encoder on the frame's command buffer: call between passes (before the level's first, after mm_shade_frame).
void mm_shadow_render(MM *c, int layer, const void *cascade, const uint8_t *draws, int n, void *atlas, float slope, float clampBias) {
	if (!c->shadowMap) return;
	id<MTLCommandBuffer> cmd = mc_frame_cmd(c->enc);
	@autoreleasepool {
		MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
		rp.depthAttachment.texture = c->shadowMap;
		rp.depthAttachment.slice = (NSUInteger) layer;
		rp.depthAttachment.loadAction = MTLLoadActionClear;
		rp.depthAttachment.clearDepth = 0.0;
		rp.depthAttachment.storeAction = MTLStoreActionStore;
		rp.renderTargetWidth = rp.renderTargetHeight = (NSUInteger) c->shadowRes;
		id<MTLRenderCommandEncoder> r = [cmd renderCommandEncoderWithDescriptor:rp];
		r.label = layer ? @"mcopt shadow far" : @"mcopt shadow near";
		[r setViewport:(MTLViewport) {0, 0, c->shadowRes, c->shadowRes, 0, 1}];
		[r setDepthStencilState:c->shadowDepth];
		[r setCullMode:MTLCullModeNone];
		[r setDepthClipMode:MTLDepthClipModeClamp];  // casters nearer the light than the cascade land at depth 1
		[r setDepthBias:0 slopeScale:slope clamp:clampBias];
		[r setVertexBytes:cascade length:80 atIndex:2];
		if (atlas) {
			[r setFragmentTexture:(id<MTLTexture>) atlas atIndex:0];
			[r setFragmentSamplerState:c->shadowAtlas atIndex:0];
		}
		int kind = -1;
		for (int i = 0; i < n; i++) {
			const uint8_t *d = draws + (size_t) i * CASTER_BYTES;
			id<MTLBuffer> vb;
			uint64_t off;
			uint32_t quads, k;
			memcpy(&vb, d, 8);
			memcpy(&off, d + 8, 8);
			memcpy(&quads, d + 16, 4);
			memcpy(&k, d + 20, 4);
			if (!vb || quads == 0 || (k == 1 && !atlas)) continue;
			if ((int) k != kind) {
				[r setRenderPipelineState:k == 1 ? c->casterCutout : c->casterSolid];
				kind = (int) k;
			}
			[r setVertexBytes:d + 24 length:16 atIndex:1];
			for (uint32_t q = 0; q < quads; q += QUADS_PER_DRAW) {
				uint32_t m = quads - q < QUADS_PER_DRAW ? quads - q : QUADS_PER_DRAW;
				[r setVertexBuffer:vb offset:(NSUInteger) (off + (uint64_t) q * 4 * 32) atIndex:0];
				[r drawIndexedPrimitives:MTLPrimitiveTypeTriangle indexCount:m * 6 indexType:MTLIndexTypeUInt32
					indexBuffer:c->quadIndices indexBufferOffset:0];
			}
		}
		[r endEncoding];
	}
}

// ---- the water's scene copy ------------------------------------------------------------------------------------------------
// The 26.x mcwater.m copies the attachments with a blit; its shaders read depth reversed (1 near), the 1.20.1 renderer's
// is GL's (0 near), so the depth copy is drawn here as 1 - depth instead (a full-screen pass writing the fragment depth).
static const char *FLIP_SOURCE =
	"#include <metal_stdlib>\n"
	"using namespace metal;\n"
	"struct V { float4 p [[position]]; };\n"
	"vertex V flip_vs(uint vid [[vertex_id]]) { V o; o.p = float4(vid == 1 ? 3.0 : -1.0, vid == 2 ? 3.0 : -1.0, 0.0, 1.0); return o; }\n"
	"struct F { float d [[depth(any)]]; };\n"
	"fragment F flip_fs(V in [[stage_in]], depth2d<float> src [[texture(0)]]) {\n"
	"  F o; o.d = 1.0 - src.read(uint2(in.p.xy)); return o; }\n";

static id<MTLTexture> newTex(id<MTLDevice> dev, MTLPixelFormat f, NSUInteger w, NSUInteger h, MTLTextureUsage usage) {
	MTLTextureDescriptor *td = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:f width:w height:h mipmapped:NO];
	td.storageMode = MTLStorageModePrivate;
	td.usage = usage;
	return [dev newTextureWithDescriptor:td];
}

int mm_water_init(MM *c, char *err, int errLen) {
	@autoreleasepool {
		id<MTLDevice> dev = c->mc->device;
		NSError *e = nil;
		id<MTLLibrary> lib = [[dev newLibraryWithSource:@(FLIP_SOURCE) options:nil error:&e] autorelease];
		if (!lib) { copyErr(e, err, errLen); return -1; }
		MTLRenderPipelineDescriptor *pd = [[MTLRenderPipelineDescriptor new] autorelease];
		pd.vertexFunction = [[lib newFunctionWithName:@"flip_vs"] autorelease];
		pd.fragmentFunction = [[lib newFunctionWithName:@"flip_fs"] autorelease];
		pd.depthAttachmentPixelFormat = MTLPixelFormatDepth32Float;
		c->flipPso = [dev newRenderPipelineStateWithDescriptor:pd error:&e];
		if (!c->flipPso) { copyErr(e, err, errLen); return -1; }
		MTLDepthStencilDescriptor *dd = [[MTLDepthStencilDescriptor new] autorelease];
		dd.depthCompareFunction = MTLCompareFunctionAlways;
		dd.depthWriteEnabled = YES;
		c->depthAlways = [dev newDepthStencilStateWithDescriptor:dd];
		if (!c->dummyColor) c->dummyColor = newTex(dev, MTLPixelFormatRGBA8Unorm, 1, 1, MTLTextureUsageShaderRead);
		c->dummyDepth = newTex(dev, MTLPixelFormatDepth32Float, 1, 1, MTLTextureUsageShaderRead);
		c->dummyHz = newTex(dev, MTLPixelFormatR32Float, 1, 1, MTLTextureUsageShaderRead);
		return 0;
	}
}

// This frame's ShadeWaterParams (water.metal; 176 bytes; state.x is set here).
void mm_water_params(MM *c, const float *p) {
	memcpy(c->waterParams, p, sizeof c->waterParams);
}

// Copies colour (RGBA8, as is) and depth (as 1 - depth) of the targets the world draws into; between passes.
void mm_water_capture(MM *c, void *colorTex, void *depthTex) {
	id<MTLTexture> color = (id<MTLTexture>) colorTex, depth = (id<MTLTexture>) depthTex;
	if (!c->flipPso || !color || !depth || depth.pixelFormat != MTLPixelFormatDepth32Float) return;
	@autoreleasepool {
		id<MTLDevice> dev = c->mc->device;
		if (!c->sceneCopy || c->sceneCopy.width != color.width || c->sceneCopy.height != color.height || c->sceneCopy.pixelFormat != color.pixelFormat) {
			[c->sceneCopy release];
			c->sceneCopy = newTex(dev, color.pixelFormat, color.width, color.height, MTLTextureUsageShaderRead);
			c->sceneCopy.label = @"mcopt water: scene copy";
		}
		id<MTLCommandBuffer> cb = mc_frame_cmd(c->enc);
		id<MTLBlitCommandEncoder> b = [cb blitCommandEncoder];
		b.label = @"mcopt water: scene copy";
		[b copyFromTexture:color toTexture:c->sceneCopy];
		[b endEncoding];
		flipDepth(c, depth, &c->depthCopy, @"mcopt water: depth copy (reversed)");
		c->waterValid = 1;
	}
}

// *into (made or remade to depth's size) = 1 - depth: GL's forward depth as the 26.x shaders read it. On the frame's command buffer.
static void flipDepth(MM *c, id<MTLTexture> depth, id<MTLTexture> *into, NSString *label) {
	if (!*into || (*into).width != depth.width || (*into).height != depth.height) {
		[*into release];
		*into = newTex(c->mc->device, MTLPixelFormatDepth32Float, depth.width, depth.height, MTLTextureUsageShaderRead | MTLTextureUsageRenderTarget);
		(*into).label = label;
	}
	id<MTLCommandBuffer> cb = mc_frame_cmd(c->enc);
	MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
	rp.depthAttachment.texture = *into;
	rp.depthAttachment.loadAction = MTLLoadActionDontCare;
	rp.depthAttachment.storeAction = MTLStoreActionStore;
	id<MTLRenderCommandEncoder> r = [cb renderCommandEncoderWithDescriptor:rp];
	r.label = label;
	[r setRenderPipelineState:c->flipPso];
	[r setDepthStencilState:c->depthAlways];
	[r setFragmentTexture:depth atIndex:0];
	[r drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
	[r endEncoding];
}
