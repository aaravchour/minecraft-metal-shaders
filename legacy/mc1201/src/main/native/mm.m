// Copyright 2026 mcopt-shade contributors
//
// Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
// License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
// law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
// OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
// limitations under the License.
//
// The 1.20.1 port's Metal side (libmm1201.dylib; Java side mcopt.legacy.Mm, driven by mcopt.legacy.MetalGL). Minecraft 1.20.1
// renders through OpenGL; MetalGL replays its GlStateManager calls here. Everything crosses as plain C: objects go out as
// retained pointers (CFBridgingRetain) and come back through mm_release. One context per game window, used only on the render
// thread. Built with ARC (build-native.sh).
//
// Orientation: shaders flip clip-space y (SPIRV-Cross flip_vert_y), so a texture's row 0 holds GL's bottom row, as in GL.
// Viewports, scissors, uploads and readbacks then keep GL's coordinates unchanged; only mm_present flips the image upright.
#import <Cocoa/Cocoa.h>
#import <Metal/Metal.h>
#import <QuartzCore/CAMetalLayer.h>
#include <string.h>

#define MM_FRAMES 3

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
	id<MTLDevice> device;
	id<MTLCommandQueue> queue;
	MMView *view;
	CAMetalLayer *layer;
	id<MTLCommandBuffer> cmd;
	id<MTLRenderCommandEncoder> render;
	id<MTLBlitCommandEncoder> blit;
	id<MTLRenderPipelineState> presentPso;
	id<MTLSamplerState> presentSampler;
	dispatch_semaphore_t frames;
	int frameOpen;
} Ctx;

static const char *PRESENT_SRC =
	"#include <metal_stdlib>\n"
	"using namespace metal;\n"
	"struct V { float4 p [[position]]; float2 uv; };\n"
	"vertex V present_vs(uint id [[vertex_id]]) {\n"
	"  float2 q = float2((id << 1) & 2, id & 2);\n"
	"  V v; v.p = float4(q * 2.0 - 1.0, 0.0, 1.0); v.uv = q; return v;\n" // uv.y 0 at the bottom: row 0 is GL's bottom row
	"}\n"
	"fragment float4 present_fs(V in [[stage_in]], texture2d<float> t [[texture(0)]], sampler s [[sampler(0)]]) {\n"
	"  return float4(t.sample(s, in.uv).rgb, 1.0);\n"
	"}\n";

static void copyErr(NSError *e, char *err, int len) {
	if (err && len > 0) {
		const char *m = e ? [[e localizedDescription] UTF8String] : "unknown error";
		strncpy(err, m, (size_t) len - 1);
		err[len - 1] = 0;
	}
}

static void endEncoders(Ctx *c) {
	if (c->render) { [c->render endEncoding]; c->render = nil; }
	if (c->blit) { [c->blit endEncoding]; c->blit = nil; }
}

static void ensureCmd(Ctx *c) {
	if (!c->cmd) c->cmd = [c->queue commandBuffer];
}

static id<MTLBlitCommandEncoder> blitEnc(Ctx *c) {
	ensureCmd(c);
	if (c->render) { [c->render endEncoding]; c->render = nil; }
	if (!c->blit) c->blit = [c->cmd blitCommandEncoder];
	return c->blit;
}

void *mm_init(void *nswindow, int vsync, char *err, int errLen) {
	@autoreleasepool {
		id<MTLDevice> device = MTLCreateSystemDefaultDevice();
		if (!device) { if (err && errLen > 0) strncpy(err, "no Metal device", (size_t) errLen - 1); return NULL; }
		Ctx *c = calloc(1, sizeof(Ctx));
		c->device = device;
		c->queue = [device newCommandQueue];
		c->frames = dispatch_semaphore_create(MM_FRAMES);
		NSWindow *window = (__bridge NSWindow *) nswindow;
		NSView *content = [window contentView];
		MMView *view = [[MMView alloc] initWithFrame:[content bounds]];
		[view setWantsLayer:YES];
		[view setAutoresizingMask:NSViewWidthSizable | NSViewHeightSizable];
		CAMetalLayer *layer = (CAMetalLayer *) [view layer];
		layer.device = device;
		layer.pixelFormat = MTLPixelFormatBGRA8Unorm;
		layer.framebufferOnly = YES;
		layer.displaySyncEnabled = vsync ? YES : NO;
		layer.contentsScale = [window backingScaleFactor];
		layer.opaque = YES;
		[content addSubview:view];
		c->view = view;
		c->layer = layer;

		NSError *e = nil;
		id<MTLLibrary> lib = [device newLibraryWithSource:@(PRESENT_SRC) options:nil error:&e];
		if (!lib) { copyErr(e, err, errLen); return NULL; }
		MTLRenderPipelineDescriptor *pd = [MTLRenderPipelineDescriptor new];
		pd.vertexFunction = [lib newFunctionWithName:@"present_vs"];
		pd.fragmentFunction = [lib newFunctionWithName:@"present_fs"];
		pd.colorAttachments[0].pixelFormat = MTLPixelFormatBGRA8Unorm;
		c->presentPso = [device newRenderPipelineStateWithDescriptor:pd error:&e];
		if (!c->presentPso) { copyErr(e, err, errLen); return NULL; }
		MTLSamplerDescriptor *sd = [MTLSamplerDescriptor new];
		sd.minFilter = MTLSamplerMinMagFilterLinear;
		sd.magFilter = MTLSamplerMinMagFilterLinear;
		c->presentSampler = [device newSamplerStateWithDescriptor:sd];
		return c;
	}
}

const char *mm_device_name(Ctx *c) {
	return [[c->device name] UTF8String];
}

void mm_set_vsync(Ctx *c, int vsync) {
	c->layer.displaySyncEnabled = vsync ? YES : NO;
}

void mm_release(void *obj) {
	if (obj) CFRelease(obj);
}

void *mm_buffer_new(Ctx *c, long size) {
	id<MTLBuffer> b = [c->device newBufferWithLength:(NSUInteger) (size > 0 ? size : 4) options:MTLResourceStorageModeShared];
	return (void *) CFBridgingRetain(b);
}

void *mm_buffer_contents(void *buf) {
	return [(__bridge id<MTLBuffer>) buf contents];
}

// fmt: 0 RGBA8Unorm, 1 R8Unorm, 2 RG8Unorm, 3 Depth32Float
static MTLPixelFormat pixelFormat(int fmt) {
	switch (fmt) {
		case 1: return MTLPixelFormatR8Unorm;
		case 2: return MTLPixelFormatRG8Unorm;
		case 3: return MTLPixelFormatDepth32Float;
		default: return MTLPixelFormatRGBA8Unorm;
	}
}

void *mm_texture_new(Ctx *c, int fmt, int w, int h, int mips) {
	MTLTextureDescriptor *d = [MTLTextureDescriptor texture2DDescriptorWithPixelFormat:pixelFormat(fmt)
		width:(NSUInteger) (w > 0 ? w : 1) height:(NSUInteger) (h > 0 ? h : 1) mipmapped:NO];
	d.mipmapLevelCount = (NSUInteger) (mips > 0 ? mips : 1);
	d.usage = MTLTextureUsageShaderRead | MTLTextureUsageRenderTarget;
	d.storageMode = MTLStorageModePrivate;
	id<MTLTexture> t = [c->device newTextureWithDescriptor:d];
	return (void *) CFBridgingRetain(t);
}

// filters 0 nearest 1 linear; mip -1 none 0 nearest 1 linear; wrap 0 repeat 1 clamp 2 mirrored repeat
static MTLSamplerAddressMode wrapMode(int w) {
	return w == 1 ? MTLSamplerAddressModeClampToEdge : w == 2 ? MTLSamplerAddressModeMirrorRepeat : MTLSamplerAddressModeRepeat;
}

void *mm_sampler_new(Ctx *c, int minF, int magF, int mip, int wrapS, int wrapT, float minLod, float maxLod) {
	MTLSamplerDescriptor *d = [MTLSamplerDescriptor new];
	d.minFilter = minF ? MTLSamplerMinMagFilterLinear : MTLSamplerMinMagFilterNearest;
	d.magFilter = magF ? MTLSamplerMinMagFilterLinear : MTLSamplerMinMagFilterNearest;
	d.mipFilter = mip < 0 ? MTLSamplerMipFilterNotMipmapped : mip ? MTLSamplerMipFilterLinear : MTLSamplerMipFilterNearest;
	d.sAddressMode = wrapMode(wrapS);
	d.tAddressMode = wrapMode(wrapT);
	d.lodMinClamp = minLod;
	d.lodMaxClamp = maxLod;
	return (void *) CFBridgingRetain([c->device newSamplerStateWithDescriptor:d]);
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

void *mm_depth_state_new(Ctx *c, int compare, int write) {
	MTLDepthStencilDescriptor *d = [MTLDepthStencilDescriptor new];
	d.depthCompareFunction = compareFn(compare);
	d.depthWriteEnabled = write ? YES : NO;
	return (void *) CFBridgingRetain([c->device newDepthStencilStateWithDescriptor:d]);
}

void *mm_library_new(Ctx *c, const char *src, char *err, int errLen) {
	@autoreleasepool {
		NSError *e = nil;
		MTLCompileOptions *o = [MTLCompileOptions new];
		o.languageVersion = MTLLanguageVersion2_4;
		id<MTLLibrary> lib = [c->device newLibraryWithSource:@(src) options:o error:&e];
		if (!lib) { copyErr(e, err, errLen); return NULL; }
		return (void *) CFBridgingRetain(lib);
	}
}

void *mm_function(void *lib, const char *name) {
	id<MTLFunction> f = [(__bridge id<MTLLibrary>) lib newFunctionWithName:@(name)];
	return f ? (void *) CFBridgingRetain(f) : NULL;
}

// Blend factors and operations arrive as MTLBlendFactor / MTLBlendOperation values (Java maps GL's).
// attrs: nAttr x {location, MTLVertexFormat, offset, bufferIndex}; layouts: nLayouts x {bufferIndex, stride, step (0 per vertex,
// 1 constant)}; blend: {enabled, srcRGB, dstRGB, srcA, dstA, opRGB, opA, writeMask}; colorFmt / depthFmt -1 = none.
void *mm_pipeline_new(Ctx *c, void *vfn, void *ffn, int nAttr, const int *attrs, int nLayouts, const int *layouts,
                      int colorFmt, int depthFmt, const int *blend, char *err, int errLen) {
	@autoreleasepool {
		MTLRenderPipelineDescriptor *pd = [MTLRenderPipelineDescriptor new];
		pd.vertexFunction = (__bridge id<MTLFunction>) vfn;
		pd.fragmentFunction = (__bridge id<MTLFunction>) ffn;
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
		id<MTLRenderPipelineState> pso = [c->device newRenderPipelineStateWithDescriptor:pd error:&e];
		if (!pso) { copyErr(e, err, errLen); return NULL; }
		return (void *) CFBridgingRetain(pso);
	}
}

// Waits until fewer than MM_FRAMES frames are in flight, then opens a command buffer. 1 if a frame was opened.
int mm_begin_frame(Ctx *c) {
	if (c->frameOpen) return 0;
	dispatch_semaphore_wait(c->frames, DISPATCH_TIME_FOREVER);
	c->frameOpen = 1;
	ensureCmd(c);
	return 1;
}

// load: 0 load, 1 clear, 2 don't care
void mm_pass_begin(Ctx *c, void *color, void *depth, int colorLoad, float r, float g, float b, float a, int depthLoad, float clearDepth) {
	ensureCmd(c);
	endEncoders(c);
	if (!color && !depth) return;
	MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
	if (color) {
		rp.colorAttachments[0].texture = (__bridge id<MTLTexture>) color;
		rp.colorAttachments[0].loadAction = colorLoad == 1 ? MTLLoadActionClear : colorLoad == 2 ? MTLLoadActionDontCare : MTLLoadActionLoad;
		rp.colorAttachments[0].clearColor = MTLClearColorMake(r, g, b, a);
		rp.colorAttachments[0].storeAction = MTLStoreActionStore;
	}
	if (depth) {
		rp.depthAttachment.texture = (__bridge id<MTLTexture>) depth;
		rp.depthAttachment.loadAction = depthLoad == 1 ? MTLLoadActionClear : depthLoad == 2 ? MTLLoadActionDontCare : MTLLoadActionLoad;
		rp.depthAttachment.clearDepth = clearDepth;
		rp.depthAttachment.storeAction = MTLStoreActionStore;
	}
	c->render = [c->cmd renderCommandEncoderWithDescriptor:rp];
	[c->render setFrontFacingWinding:MTLWindingClockwise];
}

void mm_pass_end(Ctx *c) {
	if (c->render) { [c->render endEncoding]; c->render = nil; }
}

// cull 0 none 1 back 2 front; fill 0 fill 1 lines. The caller clamps the scissor to the attachment.
void mm_set_state(Ctx *c, void *pso, void *dss, int cull, int fill, float biasUnits, float biasSlope,
                  int vx, int vy, int vw, int vh, int sx, int sy, int sw, int sh) {
	id<MTLRenderCommandEncoder> r = c->render;
	if (!r) return;
	[r setRenderPipelineState:(__bridge id<MTLRenderPipelineState>) pso];
	[r setDepthStencilState:(__bridge id<MTLDepthStencilState>) dss];
	[r setCullMode:cull == 1 ? MTLCullModeBack : cull == 2 ? MTLCullModeFront : MTLCullModeNone];
	[r setTriangleFillMode:fill ? MTLTriangleFillModeLines : MTLTriangleFillModeFill];
	[r setDepthBias:biasUnits slopeScale:biasSlope clamp:0.0f];
	MTLViewport v = {(double) vx, (double) vy, (double) vw, (double) vh, 0.0, 1.0};
	[r setViewport:v];
	MTLScissorRect s = {(NSUInteger) sx, (NSUInteger) sy, (NSUInteger) sw, (NSUInteger) sh};
	[r setScissorRect:s];
}

void mm_set_bytes(Ctx *c, int stage, const void *p, int len, int index) {
	if (!c->render) return;
	if (stage == 0) [c->render setVertexBytes:p length:(NSUInteger) len atIndex:(NSUInteger) index];
	else [c->render setFragmentBytes:p length:(NSUInteger) len atIndex:(NSUInteger) index];
}

void mm_set_buf(Ctx *c, int stage, void *buf, long off, int index) {
	if (!c->render) return;
	if (stage == 0) [c->render setVertexBuffer:(__bridge id<MTLBuffer>) buf offset:(NSUInteger) off atIndex:(NSUInteger) index];
	else [c->render setFragmentBuffer:(__bridge id<MTLBuffer>) buf offset:(NSUInteger) off atIndex:(NSUInteger) index];
}

void mm_set_tex(Ctx *c, int stage, void *tex, void *sampler, int texIndex, int samplerIndex) {
	if (!c->render) return;
	if (stage == 0) {
		if (texIndex >= 0) [c->render setVertexTexture:(__bridge id<MTLTexture>) tex atIndex:(NSUInteger) texIndex];
		if (sampler && samplerIndex >= 0) [c->render setVertexSamplerState:(__bridge id<MTLSamplerState>) sampler atIndex:(NSUInteger) samplerIndex];
	} else {
		if (texIndex >= 0) [c->render setFragmentTexture:(__bridge id<MTLTexture>) tex atIndex:(NSUInteger) texIndex];
		if (sampler && samplerIndex >= 0) [c->render setFragmentSamplerState:(__bridge id<MTLSamplerState>) sampler atIndex:(NSUInteger) samplerIndex];
	}
}

// prim: MTLPrimitiveType (0 point, 1 line, 2 line strip, 3 triangle, 4 triangle strip)
void mm_draw_indexed(Ctx *c, int prim, int count, int type32, void *ibuf, long ioff) {
	if (!c->render || count <= 0) return;
	[c->render drawIndexedPrimitives:(MTLPrimitiveType) prim indexCount:(NSUInteger) count
		indexType:type32 ? MTLIndexTypeUInt32 : MTLIndexTypeUInt16 indexBuffer:(__bridge id<MTLBuffer>) ibuf indexBufferOffset:(NSUInteger) ioff];
}

void mm_copy_buf_to_tex(Ctx *c, void *buf, long off, int rowBytes, void *tex, int level, int x, int y, int w, int h) {
	if (w <= 0 || h <= 0) return;
	[blitEnc(c) copyFromBuffer:(__bridge id<MTLBuffer>) buf sourceOffset:(NSUInteger) off sourceBytesPerRow:(NSUInteger) rowBytes
		sourceBytesPerImage:(NSUInteger) rowBytes * (NSUInteger) h sourceSize:MTLSizeMake((NSUInteger) w, (NSUInteger) h, 1)
		toTexture:(__bridge id<MTLTexture>) tex destinationSlice:0 destinationLevel:(NSUInteger) level
		destinationOrigin:MTLOriginMake((NSUInteger) x, (NSUInteger) y, 0)];
}

void mm_copy_tex(Ctx *c, void *src, int slevel, int sx, int sy, void *dst, int dlevel, int dx, int dy, int w, int h) {
	if (w <= 0 || h <= 0) return;
	[blitEnc(c) copyFromTexture:(__bridge id<MTLTexture>) src sourceSlice:0 sourceLevel:(NSUInteger) slevel
		sourceOrigin:MTLOriginMake((NSUInteger) sx, (NSUInteger) sy, 0) sourceSize:MTLSizeMake((NSUInteger) w, (NSUInteger) h, 1)
		toTexture:(__bridge id<MTLTexture>) dst destinationSlice:0 destinationLevel:(NSUInteger) dlevel
		destinationOrigin:MTLOriginMake((NSUInteger) dx, (NSUInteger) dy, 0)];
}

void mm_copy_tex_to_buf(Ctx *c, void *tex, int level, int x, int y, int w, int h, void *buf, long off, int rowBytes) {
	if (w <= 0 || h <= 0) return;
	[blitEnc(c) copyFromTexture:(__bridge id<MTLTexture>) tex sourceSlice:0 sourceLevel:(NSUInteger) level
		sourceOrigin:MTLOriginMake((NSUInteger) x, (NSUInteger) y, 0) sourceSize:MTLSizeMake((NSUInteger) w, (NSUInteger) h, 1)
		toBuffer:(__bridge id<MTLBuffer>) buf destinationOffset:(NSUInteger) off destinationBytesPerRow:(NSUInteger) rowBytes
		destinationBytesPerImage:(NSUInteger) rowBytes * (NSUInteger) h];
}

// Ends the open encoders, commits what was recorded and waits for it (readbacks). The frame stays open.
void mm_flush_wait(Ctx *c) {
	endEncoders(c);
	if (!c->cmd) return;
	id<MTLCommandBuffer> cmd = c->cmd;
	c->cmd = nil;
	[cmd commit];
	[cmd waitUntilCompleted];
	ensureCmd(c);
}

// Draws the screen texture into the next drawable (upright), presents it and closes the frame. 1 if a drawable was shown.
int mm_present(Ctx *c, void *screen, int w, int h) {
	@autoreleasepool {
		endEncoders(c);
		ensureCmd(c);
		if (w > 0 && h > 0) {
			CGSize size = CGSizeMake(w, h);
			if (!CGSizeEqualToSize(c->layer.drawableSize, size)) c->layer.drawableSize = size;
		}
		int shown = 0;
		id<CAMetalDrawable> drawable = screen ? [c->layer nextDrawable] : nil;
		if (drawable) {
			MTLRenderPassDescriptor *rp = [MTLRenderPassDescriptor renderPassDescriptor];
			rp.colorAttachments[0].texture = drawable.texture;
			rp.colorAttachments[0].loadAction = MTLLoadActionDontCare;
			rp.colorAttachments[0].storeAction = MTLStoreActionStore;
			id<MTLRenderCommandEncoder> r = [c->cmd renderCommandEncoderWithDescriptor:rp];
			[r setRenderPipelineState:c->presentPso];
			[r setFragmentTexture:(__bridge id<MTLTexture>) screen atIndex:0];
			[r setFragmentSamplerState:c->presentSampler atIndex:0];
			[r drawPrimitives:MTLPrimitiveTypeTriangle vertexStart:0 vertexCount:3];
			[r endEncoding];
			[c->cmd presentDrawable:drawable];
			shown = 1;
		}
		dispatch_semaphore_t sem = c->frames;
		[c->cmd addCompletedHandler:^(id<MTLCommandBuffer> b) { dispatch_semaphore_signal(sem); }];
		[c->cmd commit];
		c->cmd = nil;
		c->frameOpen = 0;
		return shown;
	}
}
