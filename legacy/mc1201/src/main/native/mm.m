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
		o.languageVersion = MTLLanguageVersion2_4;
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
