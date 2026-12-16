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

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeCocoa;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED;

/**
 * OpenGL as Minecraft 1.20.1 uses it, on Metal. Every GlStateManager method lands here (mixin/GlStateManagerMixin), under its
 * own name and arguments. GL's objects (buffers, vertex arrays, textures, framebuffers, shaders, programs) and its state
 * machine are kept here; a draw turns into one Metal draw with a pipeline built for the state it was made in.
 * <p>
 * Buffers: GL lets the game respecify a buffer while earlier draws that read it haven't run; every glBufferData gets fresh
 * storage. Short-lived data goes into a per-frame arena (one of three, reused once the GPU has finished the frame three frames
 * back); a buffer whose arena storage is still current when its slot comes round again is moved to its own MTLBuffer. Static
 * data gets its own MTLBuffer straight away.
 * <p>
 * Orientation: shaders flip y (GlslMsl), so textures hold GL's rows in GL's order and every GL coordinate (viewport, scissor,
 * uploads, readbacks, blits) is used as is. The window's image is turned upright when it is presented.
 * <p>
 * Render thread only, like GL.
 */
public final class MetalGL {
	private static final Logger LOG = LogUtils.getLogger();

	public static boolean active;

	private static long ctx, window;
	private static long frame;
	private static boolean frameOpen;

	// ---- constants ---------------------------------------------------------------------------------------------------------
	private static final int GL_ARRAY_BUFFER = 34962, GL_ELEMENT_ARRAY_BUFFER = 34963;
	private static final int GL_STATIC_DRAW = 35044;
	private static final int GL_FRAMEBUFFER = 36160, GL_READ_FRAMEBUFFER = 36008, GL_DRAW_FRAMEBUFFER = 36009;
	private static final int GL_COLOR_ATTACHMENT0 = 36064, GL_DEPTH_ATTACHMENT = 36096, GL_DEPTH_STENCIL_ATTACHMENT = 33306;
	private static final int GL_COLOR_BUFFER_BIT = 16384, GL_DEPTH_BUFFER_BIT = 256;
	private static final int GL_TEXTURE0 = 33984, GL_PROXY_TEXTURE_2D = 32868;
	private static final int FMT_RGBA8 = 0, FMT_R8 = 1, FMT_RG8 = 2, FMT_DEPTH = 3;
	private static final int VB_CONST = 20, VB_FIRST = 30; // vertex buffer indices: constants for missing attributes, then 30, 29, ...
	private static final int ARENA_CHUNK = 8 << 20;

	// ---- buffers ----------------------------------------------------------------------------------------------------------
	/** Where a buffer's bytes are: an MTLBuffer, an offset in it and the CPU address of that. */
	private static final class Storage {
		final long buf, off, size, cpu;
		final int slot; // arena slot, -1 = its own MTLBuffer
		boolean gpuUsed;

		Storage(long buf, long off, long size, long cpu, int slot) {
			this.buf = buf;
			this.off = off;
			this.size = size;
			this.cpu = cpu;
			this.slot = slot;
		}
	}

	private static final class Buf {
		Storage cur;
	}

	private static final class Chunk {
		final long buf, cpu, size;
		long used;

		Chunk(long buf, long cpu, long size) {
			this.buf = buf;
			this.cpu = cpu;
			this.size = size;
		}
	}

	private static final class Slot {
		final List<Chunk> chunks = new ArrayList<>();
		final List<Buf> live = new ArrayList<>();
	}

	private static final Slot[] SLOTS = {new Slot(), new Slot(), new Slot()};
	private static final Map<Integer, Buf> BUFFERS = new HashMap<>();
	private static int nextBuffer = 1, boundArrayBuffer;

	// ---- vertex arrays ----------------------------------------------------------------------------------------------------
	private static final class Attrib {
		int buffer, size, type, stride;
		boolean normalized, integer, enabled, specified;
		long pointer;
	}

	private static final class Vao {
		final Attrib[] attribs = new Attrib[16];
		int element;

		Vao() {
			for (int i = 0; i < attribs.length; i++) attribs[i] = new Attrib();
		}
	}

	private static final Map<Integer, Vao> VAOS = new HashMap<>();
	private static final Vao DEFAULT_VAO = new Vao();
	private static Vao vao = DEFAULT_VAO;
	private static int nextVao = 1;

	// ---- textures ---------------------------------------------------------------------------------------------------------
	private static final class Tex {
		long mtl;
		int fmt = -1, w, h, levels;
		int maxLevel = 1000, minFilter = 9986, magFilter = 9729, wrapS = 10497, wrapT = 10497;
		float minLod = -1000f, maxLod = 1000f;
		long sampler;
	}

	private static final Map<Integer, Tex> TEXTURES = new HashMap<>();
	private static final Map<Long, Long> SAMPLERS = new HashMap<>();
	private static final int[] BOUND = new int[32];
	private static int unit, nextTexture = 1, proxyWidth;
	private static final int[] UNPACK = new int[4]; // row length, skip rows, skip pixels, alignment (3314 + i)
	private static final int[] PACK = new int[4];   // 3330 + i
	private static Tex dummy;

	// ---- framebuffers -----------------------------------------------------------------------------------------------------
	private static final class Fbo {
		Tex color, depth;
	}

	private static final Map<Integer, Fbo> FBOS = new HashMap<>();
	private static final Map<Integer, Tex> RENDERBUFFERS = new HashMap<>();
	private static int nextFbo = 1, nextRenderbuffer = 1, drawFbo, readFbo, boundRenderbuffer;
	private static Tex screenColor, screenDepth;
	private static int screenW, screenH;

	// ---- shaders and programs -----------------------------------------------------------------------------------------------
	private static final class ShaderObj {
		final int type;
		String source = "";

		ShaderObj(int type) {
			this.type = type;
		}
	}

	private static final class Prog {
		final int id;
		int vs, fs;
		final Map<String, Integer> bound = new HashMap<>();
		GlslMsl.Result result;
		String log = "";
		long vlib, flib, vfn, ffn;
		final Map<String, Integer> locations = new HashMap<>();
		int[][] values = new int[0][];
		final Map<IntKey, Long> pipelines = new HashMap<>();
		/** A chunk shader lit by the 26.x shading (ShadeTerrain): McoptShade's location, set per draw; -1 otherwise. */
		int shadeLoc = -1;

		Prog(int id) {
			this.id = id;
		}
	}

	private static final Map<Integer, ShaderObj> SHADERS = new HashMap<>();
	private static final Map<Integer, Prog> PROGRAMS = new HashMap<>();
	private static int nextShader = 1, nextProgram = 1, currentProgram;

	// ---- fixed-function state -----------------------------------------------------------------------------------------------
	private static boolean blend, depthTest, depthMask = true, cull, scissor, polyOffset;
	private static int srcRgb = 1, dstRgb = 0, srcA = 1, dstA = 0, blendEq = 32774, depthFunc = 513, polygonMode = 6914;
	private static boolean maskR = true, maskG = true, maskB = true, maskA = true;
	private static int vx, vy, vw, vh, sx, sy, sw, sh;
	private static float offFactor, offUnits, clearR, clearG, clearB, clearA;
	private static double clearDepth = 1.0;
	private static final long[] DEPTH_STATES = new long[16];

	// ---- the open render pass -----------------------------------------------------------------------------------------------
	private static boolean passOpen;
	private static long passColor, passDepth;
	private static int passW, passH;

	private static MemorySegment scratch;
	private static long constBuf;
	private static final Set<String> WARNED = new HashSet<>();

	private MetalGL() {
	}

	// =========================================================================================================================
	// set-up and frames
	// =========================================================================================================================

	/** Called once the game's window exists (mixin/WindowMixin). Leaves GL in charge if Metal can't start. */
	public static void init(long glfwWindow, boolean vsync) {
		if (Boolean.getBoolean("mcopt.legacy.gl")) {
			LOG.info("[Metal Shaders] -Dmcopt.legacy.gl=true: rendering with OpenGL");
			return;
		}
		try {
			window = glfwWindow;
			long nsWindow = GLFWNativeCocoa.glfwGetCocoaWindow(glfwWindow);
			MemorySegment err = Arena.global().allocate(1024);
			ctx = Mm.init(nsWindow, vsync, err);
			if (ctx == 0) {
				LOG.error("[Metal Shaders] Metal didn't start ({}); rendering with OpenGL", err.getString(0));
				return;
			}
			scratch = Arena.global().allocate(1 << 16, 16);
			constBuf = Mm.bufferNew(ctx, 32);
			MemorySegment c = MemorySegment.ofAddress(Mm.bufferContents(constBuf)).reinterpret(32);
			c.fill((byte) 0);
			c.set(JAVA_FLOAT_UNALIGNED, 12, 1f); // float4(0, 0, 0, 1) at 0, int4(0) at 16
			active = true;
			LOG.info("[Metal Shaders] rendering with Metal on {}", Mm.deviceName(ctx));
			Shade1201.init(ctx);
		} catch (Throwable t) {
			LOG.error("[Metal Shaders] Metal didn't start; rendering with OpenGL", t);
			active = false;
		}
	}

	public static void setVsync(boolean vsync) {
		if (active) Mm.setVsync(ctx, vsync);
	}

	private static void ensureFrame() {
		if (frameOpen) return;
		Mm.beginFrame(ctx);
		frameOpen = true;
		recycle(SLOTS[(int) (frame % SLOTS.length)]);
		if (dummy == null) makeDummy();
		int[] w = new int[1], h = new int[1];
		GLFW.glfwGetFramebufferSize(window, w, h);
		int fw = Math.max(1, w[0]), fh = Math.max(1, h[0]);
		if (screenColor == null || fw != screenW || fh != screenH) {
			screenW = fw;
			screenH = fh;
			if (screenColor == null) {
				screenColor = new Tex();
				screenDepth = new Tex();
			}
			allocate(screenColor, FMT_RGBA8, fw, fh, 1);
			allocate(screenDepth, FMT_DEPTH, fw, fh, 1);
		}
	}

	/** The frame three frames back is done (mm_begin_frame waited for it): its arena is free again. */
	private static void recycle(Slot slot) {
		int index = Arrays.asList(SLOTS).indexOf(slot);
		for (Buf b : slot.live) {
			Storage s = b.cur;
			if (s == null || s.slot != index) continue;
			Storage own = dedicated(s.size);
			MemorySegment.copy(seg(s.cpu, s.size), 0, seg(own.cpu, own.size), 0, s.size);
			b.cur = own;
		}
		slot.live.clear();
		for (Chunk c : slot.chunks) c.used = 0;
	}

	private static final int[] SHADE_ON = {Float.floatToRawIntBits(1f)}, SHADE_OFF = {0};

	/**
	 * Shade1201, at the start of the level's render: the next ShadeFrame buffer (LegacyFrame.SIZE bytes) to pack, or 0 without
	 * the shading. Ends the open pass (the sky-view LUT gets its own); call shadeLut once packed.
	 */
	static long shadeFrame() {
		ensureFrame();
		endPass();
		return Mm.shadeFrame(ctx);
	}

	/** The sky-view LUT from the frame just packed. */
	static void shadeLut() {
		Mm.shadeLut(ctx);
	}

	/**
	 * The Metal buffer and byte offset (out[0], out[1]) holding GL buffer name's data, for draws that read it outside GL (the
	 * shadow casters); false if it has none. Marks it read by the GPU, so a later map writes to a copy.
	 */
	public static boolean bufferStorage(int name, long[] out) {
		Buf b = BUFFERS.get(name);
		if (b == null || b.cur == null) return false;
		b.cur.gpuUsed = true;
		out[0] = b.cur.buf;
		out[1] = b.cur.off;
		return true;
	}

	/** The Metal texture of GL texture name, or 0. */
	public static long textureHandle(int name) {
		Tex t = TEXTURES.get(name);
		return t == null ? 0 : t.mtl;
	}

	/** One shadow cascade (Shadow1201); between passes, like shadeFrame. */
	public static void shadowRender(int layer, MemorySegment cascade, MemorySegment draws, int n, long atlas, float slope, float clamp) {
		endPass();
		Mm.shadowRender(ctx, layer, cascade.address(), draws.address(), n, atlas, slope, clamp);
	}

	/**
	 * The water's copies of the opaque scene (Shade1201, before translucent terrain): ends the pass on the current draw
	 * target, copies its colour and depth (mm.m mm_water_capture); the next draw reopens the pass with them loaded.
	 */
	public static void waterCapture() {
		ensureFrame();
		long cm = mtl(colorOf(drawFbo)), dm = mtl(depthOf(drawFbo));
		if (cm == 0 || dm == 0) return;
		endPass();
		Mm.waterCapture(ctx, cm, dm);
	}

	/** mcclouds.m for the 1.20.1 clouds (Shade1201): sizes and this frame's passes, outside any pass. */
	static final mcopt.metal.shade.clouds.ShadeClouds.Native CLOUDS = new mcopt.metal.shade.clouds.ShadeClouds.Native() {
		@Override
		public boolean size(int hw, int hh, int mw, int mh, int dw, int dh) {
			return Mm.cloudsSize(ctx, hw, hh, mw, mh, dw, dh);
		}

		@Override
		public void render(long params, int bytes, int flags) {
			ensureFrame();
			endPass();
			Mm.cloudsRender(ctx, params, bytes, flags);
		}
	};

	private static final java.lang.foreign.MemorySegment VL_ERR = java.lang.foreign.Arena.global().allocate(1024);

	/** mcvl.m for the 1.20.1 light shafts (Shade1201): onto the current draw target's colour, with its depth; outside any pass. */
	static final mcopt.metal.shade.vl.ShadeVl.Native VL = (params, bytes, vw, vh, lw, lh, flags) -> {
		ensureFrame();
		long cm = mtl(colorOf(drawFbo)), dm = mtl(depthOf(drawFbo));
		if (cm == 0 || dm == 0) return 0;
		endPass();
		int r = Mm.vlRender(ctx, cm, dm, params, bytes, vw, vh, lw, lh, flags, VL_ERR);
		if (r != 0) LOG.error("[Metal Shaders] the light shafts failed, off from now on: {}", VL_ERR.getString(0));
		return r;
	};

	/** 0 on success: the light shafts' passes from source (MSL). */
	static int vlInit(java.lang.foreign.Arena a, String source, java.lang.foreign.MemorySegment err) {
		return Mm.vlInit(ctx, Mm.cstr(a, source), err);
	}

	/** 0 on success: the clouds' passes from source (MSL). */
	static int cloudsInit(java.lang.foreign.Arena a, String source, java.lang.foreign.MemorySegment err) {
		return Mm.cloudsInit(ctx, Mm.cstr(a, source), err);
	}

	/** This frame's ShadeLook (1280 bytes, zero until packed). */
	static long look() {
		return Mm.look(ctx);
	}

	/** This frame's water.metal ShadeWaterParams (176 bytes at params). */
	static void waterParams(long params) {
		Mm.waterParams(ctx, params);
	}

	/** The shaded sky over the current draw target (LevelRenderer.renderSky). */
	static void shadeSky() {
		ensureFrame();
		if (ensurePass()) Mm.shadeSky(ctx);
	}

	/** RenderSystem.flipFrame, in place of glfwSwapBuffers. */
	public static void present() {
		ensureFrame();
		endPass();
		Mm.present(ctx, screenColor.mtl, screenW, screenH);
		frameOpen = false;
		frame++;
	}

	// =========================================================================================================================
	// memory
	// =========================================================================================================================

	private static MemorySegment seg(long address, long size) {
		return MemorySegment.ofAddress(address).reinterpret(size);
	}

	private static Storage dedicated(long size) {
		long buf = Mm.bufferNew(ctx, Math.max(16, size));
		return new Storage(buf, 0, size, Mm.bufferContents(buf), -1);
	}

	private static Storage arena(long size, int align) {
		ensureFrame();
		int index = (int) (frame % SLOTS.length);
		Slot slot = SLOTS[index];
		for (Chunk c : slot.chunks) {
			long off = (c.used + align - 1) / align * align;
			if (off + size <= c.size) {
				c.used = off + size;
				return new Storage(c.buf, off, size, c.cpu + off, index);
			}
		}
		long chunkSize = Math.max(ARENA_CHUNK, (size + 0xffff) & ~0xffffL);
		long buf = Mm.bufferNew(ctx, chunkSize);
		Chunk c = new Chunk(buf, Mm.bufferContents(buf), chunkSize);
		slot.chunks.add(c);
		c.used = size;
		return new Storage(c.buf, 0, size, c.cpu, index);
	}

	private static void freeStorage(Storage s) {
		if (s != null && s.slot < 0) Mm.release(s.buf); // Metal keeps it alive for work already encoded
	}

	private static Storage newStorage(Buf b, long size, int usage) {
		freeStorage(b.cur);
		Storage s;
		if (usage == GL_STATIC_DRAW || size >= (1 << 20)) {
			s = dedicated(size);
		} else {
			s = arena(size, 256);
			SLOTS[s.slot].live.add(b);
		}
		b.cur = s;
		return s;
	}

	private static Buf boundBuffer(int target) {
		int name = target == GL_ELEMENT_ARRAY_BUFFER ? vao.element : target == GL_ARRAY_BUFFER ? boundArrayBuffer : 0;
		return BUFFERS.get(name);
	}

	// =========================================================================================================================
	// GlStateManager: state
	// =========================================================================================================================

	public static void _disableScissorTest() {
		scissor = false;
	}

	public static void _enableScissorTest() {
		scissor = true;
	}

	public static void _scissorBox(int x, int y, int w, int h) {
		sx = x;
		sy = y;
		sw = w;
		sh = h;
	}

	public static void _disableDepthTest() {
		depthTest = false;
	}

	public static void _enableDepthTest() {
		depthTest = true;
	}

	public static void _depthFunc(int f) {
		depthFunc = f;
	}

	public static void _depthMask(boolean m) {
		depthMask = m;
	}

	public static void _disableBlend() {
		blend = false;
	}

	public static void _enableBlend() {
		blend = true;
	}

	public static void _blendFunc(int src, int dst) {
		srcRgb = srcA = src;
		dstRgb = dstA = dst;
	}

	public static void _blendFuncSeparate(int sr, int dr, int sa, int da) {
		srcRgb = sr;
		dstRgb = dr;
		srcA = sa;
		dstA = da;
	}

	public static void glBlendFuncSeparate(int sr, int dr, int sa, int da) {
		_blendFuncSeparate(sr, dr, sa, da);
	}

	public static void _blendEquation(int eq) {
		blendEq = eq;
	}

	public static void _enableCull() {
		cull = true;
	}

	public static void _disableCull() {
		cull = false;
	}

	public static void _polygonMode(int face, int mode) {
		polygonMode = mode;
	}

	public static void _enablePolygonOffset() {
		polyOffset = true;
	}

	public static void _disablePolygonOffset() {
		polyOffset = false;
	}

	public static void _polygonOffset(float factor, float units) {
		offFactor = factor;
		offUnits = units;
	}

	public static void _enableColorLogicOp() {
		warnOnce("logic op", "colour logic ops aren't supported on Metal; drawn without");
	}

	public static void _disableColorLogicOp() {
	}

	public static void _logicOp(int op) {
	}

	/** Recorded here; GlStateManager's own copy (GlStateManager.Viewport) still updates, so this one isn't cancelled. */
	public static void _viewport(int x, int y, int w, int h) {
		vx = x;
		vy = y;
		vw = w;
		vh = h;
	}

	public static void _colorMask(boolean r, boolean g, boolean b, boolean a) {
		maskR = r;
		maskG = g;
		maskB = b;
		maskA = a;
	}

	public static void _stencilFunc(int f, int ref, int mask) {
	}

	public static void _stencilMask(int mask) {
	}

	public static void _stencilOp(int a, int b, int c) {
	}

	public static void _clearDepth(double d) {
		clearDepth = d;
	}

	public static void _clearColor(float r, float g, float b, float a) {
		clearR = r;
		clearG = g;
		clearB = b;
		clearA = a;
	}

	public static void _clearStencil(int s) {
	}

	public static void _pixelStore(int pname, int value) {
		if (pname >= 3314 && pname <= 3317) UNPACK[pname - 3314] = value;
		else if (pname >= 3330 && pname <= 3333) PACK[pname - 3330] = value;
	}

	public static int _getError() {
		return 0;
	}

	public static String _getString(int name) {
		return switch (name) {
			case 7936 -> "Apple";
			case 7937 -> active ? Mm.deviceName(ctx) + " (Metal, Metal Shaders)" : "Metal";
			case 7938 -> "3.2 Metal (Metal Shaders 1.20.1)";
			case 35724 -> "1.50";
			default -> "";
		};
	}

	public static int _getInteger(int name) {
		return switch (name) {
			case 3379 -> 16384;             // GL_MAX_TEXTURE_SIZE
			case 34930, 35660 -> 16;        // texture image units
			case 34921 -> 16;               // GL_MAX_VERTEX_ATTRIBS
			case 36006 -> drawFbo;          // GL_DRAW_FRAMEBUFFER_BINDING
			case 36010 -> readFbo;          // GL_READ_FRAMEBUFFER_BINDING
			case 34016 -> GL_TEXTURE0 + unit;
			case 32873 -> BOUND[unit];      // GL_TEXTURE_BINDING_2D
			case 35725 -> currentProgram;   // GL_CURRENT_PROGRAM
			case 34964 -> boundArrayBuffer;
			case 34965 -> vao.element;
			default -> 0;
		};
	}

	// =========================================================================================================================
	// GlStateManager: shaders and programs
	// =========================================================================================================================

	public static int glCreateShader(int type) {
		int id = nextShader++;
		SHADERS.put(id, new ShaderObj(type));
		return id;
	}

	public static void glShaderSource(int shader, List<String> source) {
		ShaderObj s = SHADERS.get(shader);
		if (s != null) s.source = String.join("", source);
	}

	public static void glCompileShader(int shader) {
	}

	public static int glGetShaderi(int shader, int pname) {
		return pname == 35713 ? 1 : 0; // GL_COMPILE_STATUS; the real compile happens at link
	}

	public static String glGetShaderInfoLog(int shader, int max) {
		return "";
	}

	public static void glDeleteShader(int shader) {
		SHADERS.remove(shader);
	}

	public static int glCreateProgram() {
		int id = nextProgram++;
		PROGRAMS.put(id, new Prog(id));
		return id;
	}

	public static void glAttachShader(int program, int shader) {
		Prog p = PROGRAMS.get(program);
		ShaderObj s = SHADERS.get(shader);
		if (p == null || s == null) return;
		if (s.type == 35633) p.vs = shader; // GL_VERTEX_SHADER
		else p.fs = shader;
	}

	public static void _glBindAttribLocation(int program, int index, CharSequence name) {
		Prog p = PROGRAMS.get(program);
		if (p != null) p.bound.put(name.toString(), index);
	}

	public static void glLinkProgram(int program) {
		Prog p = PROGRAMS.get(program);
		if (p == null) return;
		ShaderObj vs = SHADERS.get(p.vs), fs = SHADERS.get(p.fs);
		releaseProgram(p);
		if (vs == null || fs == null) {
			p.log = "a vertex and a fragment shader are needed";
			return;
		}
		try {
			GlslMsl.Result r = GlslMsl.translate(vs.source, fs.source, p.bound, Shade1201.shadeCommon());
			try (Arena a = Arena.ofConfined()) {
				MemorySegment err = a.allocate(4096);
				p.vlib = Mm.libraryNew(ctx, Mm.cstr(a, r.vsMsl()), err.address(), 4096);
				if (p.vlib == 0) throw new GlslMsl.Failure("Metal (vertex): " + err.getString(0) + "\n" + r.vsMsl());
				p.flib = Mm.libraryNew(ctx, Mm.cstr(a, r.fsMsl()), err.address(), 4096);
				if (p.flib == 0) throw new GlslMsl.Failure("Metal (fragment): " + err.getString(0) + "\n" + r.fsMsl());
				p.vfn = Mm.function(p.vlib, Mm.cstr(a, "main0"));
				p.ffn = Mm.function(p.flib, Mm.cstr(a, "main0"));
			}
			p.locations.clear();
			for (GlslMsl.Block b : new GlslMsl.Block[] {r.vsBlock(), r.fsBlock()}) {
				if (b == null) continue;
				for (GlslMsl.Member m : b.members()) p.locations.putIfAbsent(m.name(), p.locations.size());
			}
			for (String s : r.samplers().keySet()) p.locations.putIfAbsent(s, p.locations.size());
			p.values = new int[p.locations.size()][];
			p.shadeLoc = r.shaded() ? p.locations.getOrDefault(ShadeTerrain.SHADE_UNIFORM, -1) : -1;
			p.result = r;
			p.log = "";
		} catch (GlslMsl.Failure e) {
			p.result = null;
			p.log = e.getMessage();
			LOG.error("[Metal Shaders] a shader didn't translate: {}", e.getMessage());
		}
	}

	private static void releaseProgram(Prog p) {
		for (long pso : p.pipelines.values()) Mm.release(pso);
		p.pipelines.clear();
		Mm.release(p.vfn);
		Mm.release(p.ffn);
		Mm.release(p.vlib);
		Mm.release(p.flib);
		p.vfn = p.ffn = p.vlib = p.flib = 0;
		p.result = null;
	}

	public static int glGetProgrami(int program, int pname) {
		Prog p = PROGRAMS.get(program);
		if (pname == 35714) return p != null && p.result != null ? 1 : 0; // GL_LINK_STATUS
		return 0;
	}

	public static String glGetProgramInfoLog(int program, int max) {
		Prog p = PROGRAMS.get(program);
		return p == null ? "" : p.log;
	}

	public static void glDeleteProgram(int program) {
		Prog p = PROGRAMS.remove(program);
		if (p != null) releaseProgram(p);
		if (currentProgram == program) currentProgram = 0;
	}

	public static void _glUseProgram(int program) {
		currentProgram = program;
	}

	public static int _glGetUniformLocation(int program, CharSequence name) {
		Prog p = PROGRAMS.get(program);
		if (p == null || p.result == null) return -1;
		Integer l = p.locations.get(name.toString());
		return l == null ? -1 : l;
	}

	public static int _glGetAttribLocation(int program, CharSequence name) {
		Prog p = PROGRAMS.get(program);
		if (p == null || p.result == null) return -1;
		Integer l = p.result.attributes().get(name.toString());
		return l == null ? -1 : l;
	}

	private static void setUniform(int location, int[] v) {
		Prog p = PROGRAMS.get(currentProgram);
		if (p == null || location < 0 || location >= p.values.length) return;
		p.values[location] = v;
	}

	private static int[] ints(IntBuffer b) {
		int[] v = new int[b.remaining()];
		b.get(b.position(), v);
		return v;
	}

	private static int[] floats(FloatBuffer b) {
		int[] v = new int[b.remaining()];
		for (int i = 0; i < v.length; i++) v[i] = Float.floatToRawIntBits(b.get(b.position() + i));
		return v;
	}

	public static void _glUniform1(int l, IntBuffer b) {
		setUniform(l, ints(b));
	}

	public static void _glUniform1i(int l, int v) {
		setUniform(l, new int[] {v});
	}

	public static void _glUniform1(int l, FloatBuffer b) {
		setUniform(l, floats(b));
	}

	public static void _glUniform2(int l, IntBuffer b) {
		setUniform(l, ints(b));
	}

	public static void _glUniform2(int l, FloatBuffer b) {
		setUniform(l, floats(b));
	}

	public static void _glUniform3(int l, IntBuffer b) {
		setUniform(l, ints(b));
	}

	public static void _glUniform3(int l, FloatBuffer b) {
		setUniform(l, floats(b));
	}

	public static void _glUniform4(int l, IntBuffer b) {
		setUniform(l, ints(b));
	}

	public static void _glUniform4(int l, FloatBuffer b) {
		setUniform(l, floats(b));
	}

	public static void _glUniformMatrix2(int l, boolean transpose, FloatBuffer b) {
		setUniform(l, floats(b));
	}

	public static void _glUniformMatrix3(int l, boolean transpose, FloatBuffer b) {
		setUniform(l, floats(b));
	}

	public static void _glUniformMatrix4(int l, boolean transpose, FloatBuffer b) {
		setUniform(l, floats(b));
	}

	// =========================================================================================================================
	// GlStateManager: buffers and vertex arrays
	// =========================================================================================================================

	public static int _glGenBuffers() {
		int id = nextBuffer++;
		BUFFERS.put(id, new Buf());
		return id;
	}

	public static void _glDeleteBuffers(int name) {
		Buf b = BUFFERS.remove(name);
		if (b != null) freeStorage(b.cur);
		if (boundArrayBuffer == name) boundArrayBuffer = 0;
	}

	public static void _glBindBuffer(int target, int name) {
		if (target == GL_ARRAY_BUFFER) boundArrayBuffer = name;
		else if (target == GL_ELEMENT_ARRAY_BUFFER) vao.element = name;
	}

	public static void _glBufferData(int target, ByteBuffer data, int usage) {
		Buf b = boundBuffer(target);
		if (b == null) return;
		long size = data.remaining();
		Storage s = newStorage(b, size, usage);
		MemorySegment.copy(MemorySegment.ofBuffer(data), 0, seg(s.cpu, size), 0, size);
	}

	public static void _glBufferData(int target, long size, int usage) {
		Buf b = boundBuffer(target);
		if (b != null) newStorage(b, size, usage);
	}

	public static ByteBuffer _glMapBuffer(int target, int access) {
		Buf b = boundBuffer(target);
		if (b == null || b.cur == null) return null;
		Storage s = b.cur;
		if (s.gpuUsed) { // already read by encoded work: write to a copy
			Storage n = s.slot < 0 ? dedicated(s.size) : arena(s.size, 256);
			MemorySegment.copy(seg(s.cpu, s.size), 0, seg(n.cpu, n.size), 0, s.size);
			freeStorage(s);
			if (n.slot >= 0) SLOTS[n.slot].live.add(b);
			b.cur = s = n;
		}
		return MemoryUtil.memByteBuffer(s.cpu, (int) s.size);
	}

	public static void _glUnmapBuffer(int target) {
	}

	public static int _glGenVertexArrays() {
		int id = nextVao++;
		VAOS.put(id, new Vao());
		return id;
	}

	public static void _glBindVertexArray(int name) {
		Vao v = VAOS.get(name);
		vao = v != null ? v : DEFAULT_VAO;
	}

	public static void _glDeleteVertexArrays(int name) {
		Vao v = VAOS.remove(name);
		if (v != null && vao == v) vao = DEFAULT_VAO;
	}

	public static void _vertexAttribPointer(int index, int size, int type, boolean normalized, int stride, long pointer) {
		attrib(index, size, type, normalized, false, stride, pointer);
	}

	public static void _vertexAttribIPointer(int index, int size, int type, int stride, long pointer) {
		attrib(index, size, type, false, true, stride, pointer);
	}

	private static void attrib(int index, int size, int type, boolean normalized, boolean integer, int stride, long pointer) {
		if (index < 0 || index >= 16) return;
		Attrib a = vao.attribs[index];
		a.buffer = boundArrayBuffer;
		a.size = size;
		a.type = type;
		a.normalized = normalized;
		a.integer = integer;
		a.stride = stride != 0 ? stride : size * typeBytes(type);
		a.pointer = pointer;
		a.specified = true;
	}

	public static void _enableVertexAttribArray(int index) {
		if (index >= 0 && index < 16) vao.attribs[index].enabled = true;
	}

	public static void _disableVertexAttribArray(int index) {
		if (index >= 0 && index < 16) vao.attribs[index].enabled = false;
	}

	private static int typeBytes(int type) {
		return switch (type) {
			case 5120, 5121 -> 1;
			case 5122, 5123, 5131 -> 2;
			default -> 4;
		};
	}

	/** GL attribute type to MTLVertexFormat. */
	private static int vertexFormat(Attrib a) {
		int n = Math.max(1, Math.min(4, a.size));
		boolean norm = a.normalized && !a.integer;
		return switch (a.type) {
			case 5126 -> 28 + n - 1; // float
			case 5131 -> n == 1 ? 53 : 25 + n - 2; // half
			case 5121 -> norm ? (n == 1 ? 47 : 7 + n - 2) : (n == 1 ? 45 : 1 + n - 2); // unsigned byte
			case 5120 -> norm ? (n == 1 ? 48 : 10 + n - 2) : (n == 1 ? 46 : 4 + n - 2); // byte
			case 5123 -> norm ? (n == 1 ? 51 : 19 + n - 2) : (n == 1 ? 49 : 13 + n - 2); // unsigned short
			case 5122 -> norm ? (n == 1 ? 52 : 22 + n - 2) : (n == 1 ? 50 : 16 + n - 2); // short
			case 5124 -> 32 + n - 1; // int
			case 5125 -> 36 + n - 1; // unsigned int
			default -> 28 + n - 1;
		};
	}

	// =========================================================================================================================
	// GlStateManager: textures
	// =========================================================================================================================

	public static int _genTexture() {
		int id = nextTexture++;
		TEXTURES.put(id, new Tex());
		return id;
	}

	public static void _genTextures(int[] out) {
		for (int i = 0; i < out.length; i++) out[i] = _genTexture();
	}

	public static void _deleteTexture(int name) {
		Tex t = TEXTURES.remove(name);
		if (t != null) Mm.release(t.mtl);
		for (int i = 0; i < BOUND.length; i++) if (BOUND[i] == name) BOUND[i] = 0;
	}

	public static void _deleteTextures(int[] names) {
		for (int n : names) _deleteTexture(n);
	}

	public static void _bindTexture(int name) {
		if (name != 0 && !TEXTURES.containsKey(name)) TEXTURES.put(name, new Tex());
		BOUND[unit] = name;
	}

	public static void _activeTexture(int texture) {
		unit = Math.max(0, Math.min(BOUND.length - 1, texture - GL_TEXTURE0));
	}

	public static void glActiveTexture(int texture) {
		_activeTexture(texture);
	}

	public static int _getActiveTexture() {
		return GL_TEXTURE0 + unit;
	}

	private static Tex boundTex() {
		return TEXTURES.get(BOUND[unit]);
	}

	public static void _texParameter(int target, int pname, float value) {
		Tex t = boundTex();
		if (t == null) return;
		switch (pname) {
			case 33082 -> t.minLod = value;
			case 33083 -> t.maxLod = value;
			default -> _texParameter(target, pname, (int) value);
		}
		t.sampler = 0;
	}

	public static void _texParameter(int target, int pname, int value) {
		Tex t = boundTex();
		if (t == null) return;
		switch (pname) {
			case 10240 -> t.magFilter = value;
			case 10241 -> t.minFilter = value;
			case 10242 -> t.wrapS = value;
			case 10243 -> t.wrapT = value;
			case 33085 -> t.maxLevel = value;
			case 33082 -> t.minLod = value;
			case 33083 -> t.maxLod = value;
			default -> {
			}
		}
		t.sampler = 0;
	}

	public static int _getTexLevelParameter(int target, int level, int pname) {
		if (target == GL_PROXY_TEXTURE_2D) return pname == 4096 || pname == 4097 ? proxyWidth : 0;
		Tex t = boundTex();
		if (t == null || t.mtl == 0) return 0;
		return switch (pname) {
			case 4096 -> Math.max(1, t.w >> level);
			case 4097 -> Math.max(1, t.h >> level);
			default -> 0;
		};
	}

	private static int textureFormat(int internal) {
		return switch (internal) {
			case 6403, 33321 -> FMT_R8;
			case 33319, 33323 -> FMT_RG8;
			case 6402, 33189, 33190, 36012, 35056, 36013 -> FMT_DEPTH;
			default -> FMT_RGBA8;
		};
	}

	private static int formatBytes(int fmt) {
		return switch (fmt) {
			case FMT_R8 -> 1;
			case FMT_RG8 -> 2;
			default -> 4;
		};
	}

	private static void allocate(Tex t, int fmt, int w, int h, int levels) {
		Mm.release(t.mtl);
		t.mtl = Mm.textureNew(ctx, fmt, w, h, levels);
		t.fmt = fmt;
		t.w = w;
		t.h = h;
		t.levels = levels;
		t.sampler = 0;
	}

	public static void _texImage2D(int target, int level, int internal, int w, int h, int border, int format, int type, IntBuffer pixels) {
		if (target == GL_PROXY_TEXTURE_2D) {
			proxyWidth = w <= 16384 && h <= 16384 ? w : 0;
			return;
		}
		Tex t = boundTex();
		if (t == null) return;
		int fmt = textureFormat(internal);
		if (level == 0) {
			int full = 32 - Integer.numberOfLeadingZeros(Math.max(1, Math.max(w, h)));
			int levels = Math.max(1, Math.min(full, t.maxLevel + 1));
			if (t.mtl == 0 || t.fmt != fmt || t.w != w || t.h != h || t.levels != levels) {
				ensureFrame();
				allocate(t, fmt, w, h, levels);
			}
		} else if (t.mtl == 0 || level >= t.levels) {
			return;
		}
		if (pixels != null) upload(t, level, 0, 0, w, h, format, MemoryUtil.memAddress(pixels));
	}

	public static void _texSubImage2D(int target, int level, int x, int y, int w, int h, int format, int type, long pixels) {
		Tex t = boundTex();
		if (t == null || t.mtl == 0 || pixels == 0 || level >= t.levels) return;
		upload(t, level, x, y, w, h, format, pixels);
	}

	public static void _upload(int level, int x, int y, int w, int h, NativeImage.Format format, IntBuffer pixels, Consumer<IntBuffer> done) {
		try {
			_pixelStore(3314, w);
			_pixelStore(3316, 0);
			_pixelStore(3315, 0);
			format.setUnpackPixelStoreState();
			Tex t = boundTex();
			if (t != null && t.mtl != 0 && level < t.levels) upload(t, level, x, y, w, h, format.glFormat(), MemoryUtil.memAddress(pixels));
		} finally {
			done.accept(pixels);
		}
	}

	private static int channels(int glFormat) {
		return switch (glFormat) {
			case 6403, 6402 -> 1; // red, depth
			case 33319 -> 2;      // rg
			case 6407 -> 3;       // rgb
			default -> 4;         // rgba, bgra
		};
	}

	/** Pixels in GL's unpack layout into the texture's level, through the arena and a blit (ordered with the draws). */
	private static void upload(Tex t, int level, int x, int y, int w, int h, int glFormat, long pixels) {
		if (w <= 0 || h <= 0) return;
		int lw = Math.max(1, t.w >> level), lh = Math.max(1, t.h >> level);
		if (x < 0 || y < 0 || x + w > lw || y + h > lh) {
			warnOnce("upload bounds", "a texture upload outside its level was clipped");
			w = Math.min(w, lw - x);
			h = Math.min(h, lh - y);
			if (w <= 0 || h <= 0) return;
		}
		ensureFrame();
		int srcCh = channels(glFormat);
		int rowLength = UNPACK[0] > 0 ? UNPACK[0] : w;
		int align = UNPACK[3] > 0 ? UNPACK[3] : 4;
		long srcRow = ((long) rowLength * srcCh + align - 1) / align * align;
		long src = pixels + UNPACK[1] * srcRow + (long) UNPACK[2] * srcCh;
		int dstBpp = formatBytes(t.fmt);
		int dstRow = w * dstBpp;
		Storage s = arena((long) dstRow * h, 16);
		MemorySegment in = seg(src, srcRow * (h - 1) + (long) w * srcCh);
		MemorySegment out = seg(s.cpu, (long) dstRow * h);
		boolean bgra = glFormat == 32993;
		if (srcCh == dstBpp && !bgra && t.fmt != FMT_DEPTH) {
			for (int r = 0; r < h; r++) MemorySegment.copy(in, r * srcRow, out, (long) r * dstRow, dstRow);
		} else if (t.fmt == FMT_DEPTH) {
			warnOnce("depth upload", "a depth texture upload was skipped");
			return;
		} else {
			byte[] px = new byte[4];
			for (int r = 0; r < h; r++) {
				for (int c = 0; c < w; c++) {
					long o = r * srcRow + (long) c * srcCh;
					px[0] = in.get(JAVA_BYTE, o);
					px[1] = srcCh > 1 ? in.get(JAVA_BYTE, o + 1) : 0;
					px[2] = srcCh > 2 ? in.get(JAVA_BYTE, o + 2) : 0;
					px[3] = srcCh > 3 ? in.get(JAVA_BYTE, o + 3) : (byte) 255;
					if (bgra) {
						byte b = px[0];
						px[0] = px[2];
						px[2] = b;
					}
					long d = (long) r * dstRow + (long) c * dstBpp;
					for (int k = 0; k < dstBpp; k++) out.set(JAVA_BYTE, d + k, px[k]);
				}
			}
		}
		endPass();
		Mm.copyBufToTex(ctx, s.buf, s.off, dstRow, t.mtl, level, x, y, w, h);
	}

	private static long samplerFor(Tex t) {
		if (t.sampler != 0) return t.sampler;
		int minF = (t.minFilter == 9729 || t.minFilter == 9985 || t.minFilter == 9987) ? 1 : 0;
		int magF = t.magFilter == 9729 ? 1 : 0;
		int mip = t.levels <= 1 || t.minFilter == 9728 || t.minFilter == 9729 ? -1 : (t.minFilter == 9986 || t.minFilter == 9987) ? 1 : 0;
		int ws = wrap(t.wrapS), wt = wrap(t.wrapT);
		float maxLod = Math.min(t.maxLod, Math.max(0, t.levels - 1));
		float minLod = Math.max(0f, Math.min(t.minLod, maxLod));
		long key = minF | (magF << 1) | ((long) (mip + 1) << 2) | ((long) ws << 4) | ((long) wt << 6)
			| ((long) Float.floatToIntBits(minLod) << 8) ^ ((long) Float.floatToIntBits(maxLod) << 32);
		Long s = SAMPLERS.get(key);
		if (s == null) {
			s = Mm.samplerNew(ctx, minF, magF, mip, ws, wt, minLod, maxLod);
			SAMPLERS.put(key, s);
		}
		t.sampler = s;
		return s;
	}

	private static int wrap(int gl) {
		return switch (gl) {
			case 33071, 33069 -> 1;
			case 33648 -> 2;
			default -> 0;
		};
	}

	public static void _getTexImage(int target, int level, int format, int type, long pixels) {
		Tex t = boundTex();
		if (t == null || t.mtl == 0 || pixels == 0) return;
		int w = Math.max(1, t.w >> level), h = Math.max(1, t.h >> level);
		readback(t, level, 0, 0, w, h, format, pixels);
	}

	// =========================================================================================================================
	// GlStateManager: framebuffers
	// =========================================================================================================================

	public static int glGenFramebuffers() {
		int id = nextFbo++;
		FBOS.put(id, new Fbo());
		return id;
	}

	public static int glGenRenderbuffers() {
		int id = nextRenderbuffer++;
		RENDERBUFFERS.put(id, new Tex());
		return id;
	}

	public static void _glBindFramebuffer(int target, int name) {
		if (target == GL_FRAMEBUFFER || target == GL_DRAW_FRAMEBUFFER) drawFbo = name;
		if (target == GL_FRAMEBUFFER || target == GL_READ_FRAMEBUFFER) readFbo = name;
	}

	public static void _glBindRenderbuffer(int target, int name) {
		boundRenderbuffer = name;
	}

	public static void _glDeleteRenderbuffers(int name) {
		Tex t = RENDERBUFFERS.remove(name);
		if (t != null) Mm.release(t.mtl);
	}

	public static void _glDeleteFramebuffers(int name) {
		FBOS.remove(name);
		if (drawFbo == name) drawFbo = 0;
		if (readFbo == name) readFbo = 0;
	}

	public static void _glRenderbufferStorage(int target, int internal, int w, int h) {
		Tex t = RENDERBUFFERS.get(boundRenderbuffer);
		if (t == null) return;
		ensureFrame();
		allocate(t, textureFormat(internal), w, h, 1);
	}

	private static Fbo fboFor(int target) {
		return FBOS.get(target == GL_READ_FRAMEBUFFER ? readFbo : drawFbo);
	}

	public static void _glFramebufferRenderbuffer(int target, int attachment, int rbTarget, int rb) {
		Fbo f = fboFor(target);
		if (f != null) attach(f, attachment, RENDERBUFFERS.get(rb));
	}

	public static void _glFramebufferTexture2D(int target, int attachment, int texTarget, int texture, int level) {
		Fbo f = fboFor(target);
		if (f != null) attach(f, attachment, texture == 0 ? null : TEXTURES.get(texture));
	}

	private static void attach(Fbo f, int attachment, Tex t) {
		if (attachment == GL_COLOR_ATTACHMENT0) f.color = t;
		else if (attachment == GL_DEPTH_ATTACHMENT || attachment == GL_DEPTH_STENCIL_ATTACHMENT) f.depth = t;
	}

	public static int glCheckFramebufferStatus(int target) {
		return 36053; // GL_FRAMEBUFFER_COMPLETE
	}

	private static Tex colorOf(int fbo) {
		if (fbo == 0) return screenColor;
		Fbo f = FBOS.get(fbo);
		return f == null ? null : f.color;
	}

	private static Tex depthOf(int fbo) {
		if (fbo == 0) return screenDepth;
		Fbo f = FBOS.get(fbo);
		return f == null ? null : f.depth;
	}

	private static long mtl(Tex t) {
		return t == null ? 0 : t.mtl;
	}

	public static void _glBlitFrameBuffer(int sx0, int sy0, int sx1, int sy1, int dx0, int dy0, int dx1, int dy1, int mask, int filter) {
		ensureFrame();
		int w = Math.min(Math.abs(sx1 - sx0), Math.abs(dx1 - dx0)), h = Math.min(Math.abs(sy1 - sy0), Math.abs(dy1 - dy0));
		if (Math.abs(sx1 - sx0) != Math.abs(dx1 - dx0) || Math.abs(sy1 - sy0) != Math.abs(dy1 - dy0)) {
			warnOnce("scaled blit", "a scaled framebuffer blit was copied without scaling");
		}
		endPass();
		if ((mask & GL_COLOR_BUFFER_BIT) != 0) copyRegion(colorOf(readFbo), Math.min(sx0, sx1), Math.min(sy0, sy1), colorOf(drawFbo),
			Math.min(dx0, dx1), Math.min(dy0, dy1), w, h);
		if ((mask & GL_DEPTH_BUFFER_BIT) != 0) copyRegion(depthOf(readFbo), Math.min(sx0, sx1), Math.min(sy0, sy1), depthOf(drawFbo),
			Math.min(dx0, dx1), Math.min(dy0, dy1), w, h);
	}

	public static void _glCopyTexSubImage2D(int target, int level, int xoff, int yoff, int x, int y, int w, int h) {
		ensureFrame();
		endPass();
		Tex dst = boundTex();
		Tex src = colorOf(readFbo);
		if (dst == null || src == null || dst.fmt != src.fmt) return;
		copyRegion(src, x, y, dst, xoff, yoff, w, h);
	}

	private static void copyRegion(Tex src, int sx, int sy, Tex dst, int dx, int dy, int w, int h) {
		if (src == null || dst == null || src.mtl == 0 || dst.mtl == 0 || src.fmt != dst.fmt) return;
		w = Math.min(w, Math.min(src.w - sx, dst.w - dx));
		h = Math.min(h, Math.min(src.h - sy, dst.h - dy));
		if (w <= 0 || h <= 0 || sx < 0 || sy < 0 || dx < 0 || dy < 0) return;
		Mm.copyTex(ctx, src.mtl, 0, sx, sy, dst.mtl, 0, dx, dy, w, h);
	}

	public static void _readPixels(int x, int y, int w, int h, int format, int type, ByteBuffer out) {
		Tex t = format == 6402 ? depthOf(readFbo) : colorOf(readFbo);
		if (t != null) readback(t, 0, x, y, w, h, format, MemoryUtil.memAddress(out));
	}

	public static void _readPixels(int x, int y, int w, int h, int format, int type, long out) {
		Tex t = format == 6402 ? depthOf(readFbo) : colorOf(readFbo);
		if (t != null && out != 0) readback(t, 0, x, y, w, h, format, out);
	}

	/** GPU to CPU: waits for everything recorded so far. Rows come back in GL's order (row 0 first). */
	private static void readback(Tex t, int level, int x, int y, int w, int h, int glFormat, long dst) {
		ensureFrame();
		int lw = Math.max(1, t.w >> level), lh = Math.max(1, t.h >> level);
		x = Math.max(0, x);
		y = Math.max(0, y);
		w = Math.min(w, lw - x);
		h = Math.min(h, lh - y);
		if (w <= 0 || h <= 0) return;
		int bpp = formatBytes(t.fmt);
		int row = w * bpp;
		Storage tmp = dedicated((long) row * h);
		endPass();
		Mm.copyTexToBuf(ctx, t.mtl, level, x, y, w, h, tmp.buf, 0, row);
		Mm.flushWait(ctx);
		int outCh = channels(glFormat);
		int align = PACK[3] > 0 ? PACK[3] : 4;
		int rowLength = PACK[0] > 0 ? PACK[0] : w;
		long outRow = ((long) rowLength * outCh + align - 1) / align * align;
		MemorySegment in = seg(tmp.cpu, (long) row * h);
		MemorySegment out = seg(dst, outRow * (h - 1) + (long) w * outCh);
		if (outCh == bpp && glFormat != 32993) {
			for (int r = 0; r < h; r++) MemorySegment.copy(in, (long) r * row, out, r * outRow, (long) w * outCh);
		} else {
			for (int r = 0; r < h; r++) {
				for (int c = 0; c < w; c++) {
					long o = (long) r * row + (long) c * bpp, d = r * outRow + (long) c * outCh;
					for (int k = 0; k < outCh; k++) {
						int src = glFormat == 32993 && k < 3 ? 2 - k : k;
						out.set(JAVA_BYTE, d + k, src < bpp ? in.get(JAVA_BYTE, o + src) : (byte) 255);
					}
				}
			}
		}
		freeStorage(tmp);
	}

	public static void _glDrawPixels(int w, int h, int format, int type, long pixels) {
		warnOnce("drawPixels", "glDrawPixels isn't supported on Metal");
	}

	// =========================================================================================================================
	// passes, clears and draws
	// =========================================================================================================================

	private static void endPass() {
		if (passOpen) {
			Mm.passEnd(ctx);
			passOpen = false;
		}
	}

	private static boolean beginPass(boolean clearColor, boolean clearDepthToo) {
		Tex c = colorOf(drawFbo), d = depthOf(drawFbo);
		long cm = mtl(c), dm = mtl(d);
		if (cm == 0 && dm == 0) return false;
		Mm.passBegin(ctx, cm, dm, clearColor ? 1 : 0, clearR, clearG, clearB, clearA, clearDepthToo ? 1 : 0, (float) clearDepth);
		passOpen = true;
		passColor = cm;
		passDepth = dm;
		Tex size = cm != 0 ? c : d;
		passW = size.w;
		passH = size.h;
		return true;
	}

	private static boolean ensurePass() {
		long cm = mtl(colorOf(drawFbo)), dm = mtl(depthOf(drawFbo));
		if (passOpen && passColor == cm && passDepth == dm) return true;
		endPass();
		return beginPass(false, false);
	}

	public static void _clear(int mask, boolean checkError) {
		ensureFrame();
		boolean color = (mask & GL_COLOR_BUFFER_BIT) != 0 && (maskR || maskG || maskB || maskA);
		boolean depth = (mask & GL_DEPTH_BUFFER_BIT) != 0 && depthMask;
		if (!color && !depth) return;
		endPass();
		beginPass(color, depth);
	}

	private static long depthState() {
		int compare = depthTest ? Math.max(0, Math.min(7, depthFunc - 512)) : 7;
		boolean write = depthTest && depthMask;
		int i = compare * 2 + (write ? 1 : 0);
		if (DEPTH_STATES[i] == 0) DEPTH_STATES[i] = Mm.depthStateNew(ctx, compare, write);
		return DEPTH_STATES[i];
	}

	private static int blendFactor(int gl) {
		return switch (gl) {
			case 0 -> 0;
			case 1 -> 1;
			case 768 -> 2;
			case 769 -> 3;
			case 770 -> 4;
			case 771 -> 5;
			case 772 -> 8;
			case 773 -> 9;
			case 774 -> 6;
			case 775 -> 7;
			case 776 -> 10;
			case 32769 -> 11;
			case 32770 -> 12;
			case 32771 -> 13;
			case 32772 -> 14;
			default -> 1;
		};
	}

	private static int blendOp(int gl) {
		return switch (gl) {
			case 32778 -> 1;
			case 32779 -> 2;
			case 32775 -> 3;
			case 32776 -> 4;
			default -> 0;
		};
	}

	/** An int[] as a hash key. */
	private record IntKey(int[] a, int hash) {
		IntKey(int[] a) {
			this(a, Arrays.hashCode(a));
		}

		@Override
		public boolean equals(Object o) {
			return o instanceof IntKey k && k.hash == hash && Arrays.equals(k.a, a);
		}

		@Override
		public int hashCode() {
			return hash;
		}
	}

	private static final int[] KEY = new int[256];
	private static final Storage[] GROUP_STORAGE = new Storage[8];
	private static final long[] GROUP_BASE = new long[8];
	private static final int[] GROUP_BUFFER = new int[8], GROUP_STRIDE = new int[8];

	public static void _drawElements(int mode, int count, int type, long offset) {
		Prog p = PROGRAMS.get(currentProgram);
		if (p == null || p.result == null || count <= 0) return;
		ensureFrame();
		if (!ensurePass()) return;
		Buf eb = BUFFERS.get(vao.element);
		if (eb == null || eb.cur == null) return;

		// vertex layout: attributes grouped by (buffer, stride, base); missing ones read a constant
		Tex color = colorOf(drawFbo), depth = depthOf(drawFbo);
		int k = 0;
		KEY[k++] = p.id;
		KEY[k++] = color != null && color.mtl != 0 ? color.fmt : -1;
		KEY[k++] = depth != null && depth.mtl != 0 ? depth.fmt : -1;
		int writeMask = (maskR ? 8 : 0) | (maskG ? 4 : 0) | (maskB ? 2 : 0) | (maskA ? 1 : 0);
		KEY[k++] = blend ? 1 : 0;
		KEY[k++] = blendFactor(srcRgb);
		KEY[k++] = blendFactor(dstRgb);
		KEY[k++] = blendFactor(srcA);
		KEY[k++] = blendFactor(dstA);
		KEY[k++] = blendOp(blendEq);
		KEY[k++] = blendOp(blendEq);
		KEY[k++] = writeMask;
		int attrStart = k;
		k++; // attribute count
		int groups = 0, nAttr = 0;
		boolean needConst = false;
		for (Map.Entry<String, Integer> e : p.result.attributes().entrySet()) {
			int loc = e.getValue();
			if (loc < 0 || loc >= 16) continue;
			Attrib a = vao.attribs[loc];
			Buf b = a.enabled && a.specified ? BUFFERS.get(a.buffer) : null;
			if (b == null || b.cur == null) {
				String t = p.result.attributeTypes().get(e.getKey());
				boolean intType = t != null && (t.startsWith("i") || t.startsWith("u"));
				KEY[k++] = loc;
				KEY[k++] = intType ? 35 : 31;
				KEY[k++] = intType ? 16 : 0;
				KEY[k++] = VB_CONST;
				needConst = true;
			} else {
				long base = a.stride > 0 ? a.pointer / a.stride * a.stride : a.pointer;
				int g = 0;
				while (g < groups && !(GROUP_BUFFER[g] == a.buffer && GROUP_STRIDE[g] == a.stride && GROUP_BASE[g] == base)) g++;
				if (g == groups) {
					if (groups == GROUP_BUFFER.length) continue;
					GROUP_BUFFER[g] = a.buffer;
					GROUP_STRIDE[g] = a.stride;
					GROUP_BASE[g] = base;
					GROUP_STORAGE[g] = b.cur;
					groups++;
				}
				KEY[k++] = loc;
				KEY[k++] = vertexFormat(a);
				KEY[k++] = (int) (a.pointer - base);
				KEY[k++] = VB_FIRST - g;
			}
			nAttr++;
		}
		KEY[attrStart] = nAttr;
		KEY[k++] = groups + (needConst ? 1 : 0);
		for (int g = 0; g < groups; g++) {
			KEY[k++] = VB_FIRST - g;
			KEY[k++] = GROUP_STRIDE[g];
			KEY[k++] = 0;
		}
		if (needConst) {
			KEY[k++] = VB_CONST;
			KEY[k++] = 32;
			KEY[k++] = 1;
		}
		IntKey key = new IntKey(Arrays.copyOf(KEY, k));
		Long pso = p.pipelines.get(key);
		if (pso == null) {
			pso = buildPipeline(p, key.a(), attrStart);
			p.pipelines.put(key, pso);
		}
		if (pso == 0) return;

		// fixed state
		int tw = passW, th = passH;
		int cx = 0, cy = 0, cw = tw, ch = th;
		if (scissor) {
			cx = Math.max(0, Math.min(sx, tw));
			cy = Math.max(0, Math.min(sy, th));
			cw = Math.max(0, Math.min(sx + sw, tw) - cx);
			ch = Math.max(0, Math.min(sy + sh, th) - cy);
			if (cw == 0 || ch == 0) return;
		}
		Mm.setState(ctx, pso, depthState(), cull ? 1 : 0, polygonMode == 6913 ? 1 : 0, polyOffset ? offUnits : 0f,
			polyOffset ? offFactor : 0f, vx, vy, vw, vh, cx, cy, cw, ch);

		for (int g = 0; g < groups; g++) {
			Storage s = GROUP_STORAGE[g];
			s.gpuUsed = true;
			Mm.setBuf(ctx, 0, s.buf, s.off + GROUP_BASE[g], VB_FIRST - g);
		}
		if (needConst) Mm.setBuf(ctx, 0, constBuf, 0, VB_CONST);

		if (p.result.shaded()) {
			if (p.shadeLoc >= 0) p.values[p.shadeLoc] = Shade1201.on ? SHADE_ON : SHADE_OFF;
			Mm.shadeBind(ctx);
		}
		bindUniforms(p, p.result.vsBlock(), 0);
		bindUniforms(p, p.result.fsBlock(), 1);
		bindTextures(p, p.result.samplersVs(), 0);
		bindTextures(p, p.result.samplersFs(), 1);

		// indices
		Storage is = eb.cur;
		is.gpuUsed = true;
		int prim;
		switch (mode) {
			case 0 -> prim = 0;
			case 1 -> prim = 1;
			case 3 -> prim = 2;
			case 5 -> prim = 4;
			case 6 -> {
				drawFan(is, count, type, offset);
				return;
			}
			default -> prim = 3;
		}
		if (type == 5121) { // unsigned byte indices: Metal has none
			Storage w = arena(count * 2L, 4);
			MemorySegment in = seg(is.cpu + offset, count), out = seg(w.cpu, count * 2L);
			for (int i = 0; i < count; i++) out.set(JAVA_SHORT_UNALIGNED, i * 2L, (short) (in.get(JAVA_BYTE, i) & 0xff));
			Mm.drawIndexed(ctx, prim, count, false, w.buf, w.off);
			return;
		}
		Mm.drawIndexed(ctx, prim, count, type == 5125, is.buf, is.off + offset);
	}

	private static void drawFan(Storage is, int count, int type, long offset) {
		if (count < 3) return;
		int tris = count - 2;
		Storage w = arena(tris * 12L, 4);
		MemorySegment in = seg(is.cpu + offset, (long) count * 4), out = seg(w.cpu, tris * 12L);
		int first = index(in, type, 0);
		for (int i = 0; i < tris; i++) {
			out.set(JAVA_INT_UNALIGNED, i * 12L, first);
			out.set(JAVA_INT_UNALIGNED, i * 12L + 4, index(in, type, i + 1));
			out.set(JAVA_INT_UNALIGNED, i * 12L + 8, index(in, type, i + 2));
		}
		Mm.drawIndexed(ctx, 3, tris * 3, true, w.buf, w.off);
	}

	private static int index(MemorySegment in, int type, int i) {
		return switch (type) {
			case 5121 -> in.get(JAVA_BYTE, i) & 0xff;
			case 5123 -> in.get(JAVA_SHORT_UNALIGNED, i * 2L) & 0xffff;
			default -> in.get(JAVA_INT_UNALIGNED, i * 4L);
		};
	}

	private static long buildPipeline(Prog p, int[] key, int attrStart) {
		int nAttr = key[attrStart];
		int at = attrStart + 1;
		int nLayouts = key[at + nAttr * 4];
		try (Arena a = Arena.ofConfined()) {
			MemorySegment attrs = a.allocate(JAVA_INT, Math.max(1, nAttr * 4));
			for (int i = 0; i < nAttr * 4; i++) attrs.setAtIndex(JAVA_INT, i, key[at + i]);
			int lt = at + nAttr * 4 + 1;
			MemorySegment layouts = a.allocate(JAVA_INT, Math.max(1, nLayouts * 3));
			for (int i = 0; i < nLayouts * 3; i++) layouts.setAtIndex(JAVA_INT, i, key[lt + i]);
			MemorySegment blendArr = a.allocate(JAVA_INT, 8);
			for (int i = 0; i < 8; i++) blendArr.setAtIndex(JAVA_INT, i, key[3 + i]);
			MemorySegment err = a.allocate(2048);
			long pso = Mm.pipelineNew(ctx, p.vfn, p.ffn, nAttr, attrs.address(), nLayouts, layouts.address(), key[1], key[2],
				blendArr.address(), err.address(), 2048);
			if (pso == 0) LOG.error("[Metal Shaders] a pipeline didn't build: {}", err.getString(0));
			return pso;
		}
	}

	private static void bindUniforms(Prog p, GlslMsl.Block block, int stage) {
		if (block == null) return;
		int size = block.size();
		MemorySegment dst = size <= 4096 ? scratch : null;
		Storage s = null;
		if (dst == null) {
			s = arena(size, 256);
			dst = seg(s.cpu, size);
		}
		dst.asSlice(0, size).fill((byte) 0);
		for (GlslMsl.Member m : block.members()) {
			Integer loc = p.locations.get(m.name());
			int[] v = loc == null ? null : p.values[loc];
			if (v == null) continue;
			int rows = m.vecSize(), cols = Math.max(1, m.columns());
			int per = rows * cols;
			for (int e = 0; e < m.arraySize(); e++) {
				for (int c = 0; c < cols; c++) {
					for (int r = 0; r < rows; r++) {
						int src = e * per + c * rows + r;
						if (src >= v.length) break;
						long off = m.offset() + (long) e * m.arrayStride() + (long) c * m.matrixStride() + r * 4L;
						if (off + 4 <= size) dst.set(JAVA_INT_UNALIGNED, off, v[src]);
					}
				}
			}
		}
		if (s == null) Mm.setBytes(ctx, stage, scratch.address(), size, 0);
		else Mm.setBuf(ctx, stage, s.buf, s.off, 0);
	}

	private static void bindTextures(Prog p, List<String> names, int stage) {
		for (String name : names) {
			Integer binding = p.result.samplers().get(name);
			Integer loc = p.locations.get(name);
			if (binding == null) continue;
			int[] v = loc == null ? null : p.values[loc];
			int u = v != null && v.length > 0 ? v[0] : 0;
			Tex t = u >= 0 && u < BOUND.length ? TEXTURES.get(BOUND[u]) : null;
			if (t == null || t.mtl == 0) t = dummy;
			Mm.setTex(ctx, stage, t.mtl, samplerFor(t), binding, binding);
		}
	}

	/** What an unbound or empty texture unit reads: opaque black, as GL gives for an incomplete texture. */
	private static void makeDummy() {
		dummy = new Tex();
		allocate(dummy, FMT_RGBA8, 1, 1, 1);
		dummy.minFilter = 9728;
		dummy.magFilter = 9728;
		Storage s = arena(4, 16);
		seg(s.cpu, 4).set(JAVA_INT_UNALIGNED, 0, 0xff000000);
		Mm.copyBufToTex(ctx, s.buf, s.off, 4, dummy.mtl, 0, 0, 0, 1, 1);
	}

	private static void warnOnce(String key, String message) {
		if (WARNED.add(key)) LOG.warn("[Metal Shaders] {}", message);
	}
}
