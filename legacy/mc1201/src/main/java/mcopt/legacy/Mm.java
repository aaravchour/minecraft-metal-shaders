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

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Downcalls into libmm1201.dylib (src/main/native/mm.m). Pointers cross as longs (arm64 passes both in x registers); 0 is
 * null. Render thread only.
 */
final class Mm {
	private static final MethodHandle INIT, DEVICE_NAME, SET_VSYNC, RELEASE, BUFFER_NEW, BUFFER_CONTENTS, TEXTURE_NEW, SAMPLER_NEW,
		DEPTH_STATE_NEW, LIBRARY_NEW, FUNCTION, PIPELINE_NEW, BEGIN_FRAME, PASS_BEGIN, PASS_END, SET_STATE, SET_BYTES, SET_BUF,
		SET_TEX, DRAW_INDEXED, COPY_BUF_TO_TEX, COPY_TEX, COPY_TEX_TO_BUF, FLUSH_WAIT, PRESENT,
		SHADE_INIT, SHADE_FRAME, SHADE_LUT, SHADE_BIND, SHADE_SKY, SHADOW_INIT, SHADOW_RENDER, WATER_INIT, WATER_PARAMS, WATER_CAPTURE, CLOUDS_INIT, CLOUDS_SIZE, CLOUDS_RENDER, LOOK, VL_INIT, VL_RENDER;

	static {
		Path lib = extract();
		SymbolLookup lookup = SymbolLookup.libraryLookup(lib, Arena.global());
		Linker linker = Linker.nativeLinker();
		INIT = h(linker, lookup, "mm_init", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT);
		DEVICE_NAME = h(linker, lookup, "mm_device_name", JAVA_LONG, JAVA_LONG);
		SET_VSYNC = v(linker, lookup, "mm_set_vsync", JAVA_LONG, JAVA_INT);
		RELEASE = v(linker, lookup, "mm_release", JAVA_LONG);
		BUFFER_NEW = h(linker, lookup, "mm_buffer_new", JAVA_LONG, JAVA_LONG, JAVA_LONG);
		BUFFER_CONTENTS = h(linker, lookup, "mm_buffer_contents", JAVA_LONG, JAVA_LONG);
		TEXTURE_NEW = h(linker, lookup, "mm_texture_new", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT);
		SAMPLER_NEW = h(linker, lookup, "mm_sampler_new", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_FLOAT, JAVA_FLOAT);
		DEPTH_STATE_NEW = h(linker, lookup, "mm_depth_state_new", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT);
		LIBRARY_NEW = h(linker, lookup, "mm_library_new", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
		FUNCTION = h(linker, lookup, "mm_function", JAVA_LONG, JAVA_LONG, JAVA_LONG);
		PIPELINE_NEW = h(linker, lookup, "mm_pipeline_new", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT,
			JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT);
		BEGIN_FRAME = h(linker, lookup, "mm_begin_frame", JAVA_INT, JAVA_LONG);
		PASS_BEGIN = v(linker, lookup, "mm_pass_begin", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_FLOAT, JAVA_FLOAT, JAVA_FLOAT, JAVA_FLOAT,
			JAVA_INT, JAVA_FLOAT);
		PASS_END = v(linker, lookup, "mm_pass_end", JAVA_LONG);
		SET_STATE = v(linker, lookup, "mm_set_state", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_FLOAT, JAVA_FLOAT,
			JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT);
		SET_BYTES = v(linker, lookup, "mm_set_bytes", JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT);
		SET_BUF = v(linker, lookup, "mm_set_buf", JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT);
		SET_TEX = v(linker, lookup, "mm_set_tex", JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT);
		DRAW_INDEXED = v(linker, lookup, "mm_draw_indexed", JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_LONG);
		COPY_BUF_TO_TEX = v(linker, lookup, "mm_copy_buf_to_tex", JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT,
			JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT);
		COPY_TEX = v(linker, lookup, "mm_copy_tex", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT,
			JAVA_INT, JAVA_INT);
		COPY_TEX_TO_BUF = v(linker, lookup, "mm_copy_tex_to_buf", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT,
			JAVA_LONG, JAVA_LONG, JAVA_INT);
		FLUSH_WAIT = v(linker, lookup, "mm_flush_wait", JAVA_LONG);
		PRESENT = h(linker, lookup, "mm_present", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT);
		SHADE_INIT = h(linker, lookup, "mm_shade_init", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
		SHADE_FRAME = h(linker, lookup, "mm_shade_frame", JAVA_LONG, JAVA_LONG);
		SHADE_LUT = v(linker, lookup, "mm_shade_lut", JAVA_LONG);
		SHADE_BIND = v(linker, lookup, "mm_shade_bind", JAVA_LONG);
		SHADE_SKY = v(linker, lookup, "mm_shade_sky", JAVA_LONG);
		SHADOW_INIT = h(linker, lookup, "mm_shadow_init", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT);
		WATER_INIT = h(linker, lookup, "mm_water_init", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT);
		CLOUDS_INIT = h(linker, lookup, "mm_clouds_init", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
		CLOUDS_SIZE = h(linker, lookup, "mm_clouds_size", JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT);
		CLOUDS_RENDER = v(linker, lookup, "mm_clouds_render", JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT);
		LOOK = h(linker, lookup, "mm_look", JAVA_LONG, JAVA_LONG);
		VL_INIT = h(linker, lookup, "mm_vl_init", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT);
		VL_RENDER = h(linker, lookup, "mm_vl_render", JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT,
			JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_INT);
		WATER_PARAMS = v(linker, lookup, "mm_water_params", JAVA_LONG, JAVA_LONG);
		WATER_CAPTURE = v(linker, lookup, "mm_water_capture", JAVA_LONG, JAVA_LONG, JAVA_LONG);
		SHADOW_RENDER = v(linker, lookup, "mm_shadow_render", JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_FLOAT, JAVA_FLOAT);
	}

	private Mm() {
	}

	private static Path extract() {
		try (InputStream in = Mm.class.getResourceAsStream("/natives/libmm1201.dylib")) {
			if (in == null) throw new IllegalStateException("libmm1201.dylib missing from the mod jar");
			Path dir = Files.createTempDirectory("mm1201");
			Path lib = dir.resolve("libmm1201.dylib");
			Files.copy(in, lib, StandardCopyOption.REPLACE_EXISTING);
			lib.toFile().deleteOnExit();
			dir.toFile().deleteOnExit();
			return lib;
		} catch (IOException e) {
			throw new IllegalStateException("can't extract libmm1201.dylib", e);
		}
	}

	private static MethodHandle h(Linker linker, SymbolLookup lookup, String name, ValueLayout ret, ValueLayout... args) {
		return linker.downcallHandle(lookup.find(name).orElseThrow(() -> new IllegalStateException(name)), FunctionDescriptor.of(ret, args));
	}

	private static MethodHandle v(Linker linker, SymbolLookup lookup, String name, ValueLayout... args) {
		return linker.downcallHandle(lookup.find(name).orElseThrow(() -> new IllegalStateException(name)), FunctionDescriptor.ofVoid(args));
	}

	private static RuntimeException fail(Throwable t) {
		return t instanceof RuntimeException r ? r : new IllegalStateException(t);
	}

	/** A NUL-terminated copy of s in the arena; its address. */
	static long cstr(Arena arena, String s) {
		return arena.allocateFrom(s, StandardCharsets.UTF_8).address();
	}

	static String readCstr(long address) {
		if (address == 0) return "";
		return MemorySegment.ofAddress(address).reinterpret(Long.MAX_VALUE).getString(0, StandardCharsets.UTF_8);
	}

	static long init(long nsWindow, boolean vsync, MemorySegment err) {
		try {
			return (long) INIT.invokeExact(nsWindow, vsync ? 1 : 0, err.address(), (int) err.byteSize());
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static String deviceName(long ctx) {
		try {
			return readCstr((long) DEVICE_NAME.invokeExact(ctx));
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void setVsync(long ctx, boolean vsync) {
		try {
			SET_VSYNC.invokeExact(ctx, vsync ? 1 : 0);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void release(long obj) {
		if (obj == 0) return;
		try {
			RELEASE.invokeExact(obj);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static long bufferNew(long ctx, long size) {
		try {
			return (long) BUFFER_NEW.invokeExact(ctx, size);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static long bufferContents(long buf) {
		try {
			return (long) BUFFER_CONTENTS.invokeExact(buf);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static long textureNew(long ctx, int fmt, int w, int h, int mips) {
		try {
			return (long) TEXTURE_NEW.invokeExact(ctx, fmt, w, h, mips);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static long samplerNew(long ctx, int minF, int magF, int mip, int wrapS, int wrapT, float minLod, float maxLod) {
		try {
			return (long) SAMPLER_NEW.invokeExact(ctx, minF, magF, mip, wrapS, wrapT, minLod, maxLod);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static long depthStateNew(long ctx, int compare, boolean write) {
		try {
			return (long) DEPTH_STATE_NEW.invokeExact(ctx, compare, write ? 1 : 0);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static long libraryNew(long ctx, long src, long err, int errLen) {
		try {
			return (long) LIBRARY_NEW.invokeExact(ctx, src, err, errLen);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static long function(long lib, long name) {
		try {
			return (long) FUNCTION.invokeExact(lib, name);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static long pipelineNew(long ctx, long vfn, long ffn, int nAttr, long attrs, int nLayouts, long layouts, int colorFmt, int depthFmt,
	                        long blend, long err, int errLen) {
		try {
			return (long) PIPELINE_NEW.invokeExact(ctx, vfn, ffn, nAttr, attrs, nLayouts, layouts, colorFmt, depthFmt, blend, err, errLen);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static boolean beginFrame(long ctx) {
		try {
			return (int) BEGIN_FRAME.invokeExact(ctx) != 0;
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void passBegin(long ctx, long color, long depth, int colorLoad, float r, float g, float b, float a, int depthLoad, float clearDepth) {
		try {
			PASS_BEGIN.invokeExact(ctx, color, depth, colorLoad, r, g, b, a, depthLoad, clearDepth);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void passEnd(long ctx) {
		try {
			PASS_END.invokeExact(ctx);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void setState(long ctx, long pso, long dss, int cull, int fill, float biasUnits, float biasSlope, int vx, int vy, int vw, int vh,
	                     int sx, int sy, int sw, int sh) {
		try {
			SET_STATE.invokeExact(ctx, pso, dss, cull, fill, biasUnits, biasSlope, vx, vy, vw, vh, sx, sy, sw, sh);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void setBytes(long ctx, int stage, long p, int len, int index) {
		try {
			SET_BYTES.invokeExact(ctx, stage, p, len, index);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void setBuf(long ctx, int stage, long buf, long off, int index) {
		try {
			SET_BUF.invokeExact(ctx, stage, buf, off, index);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void setTex(long ctx, int stage, long tex, long sampler, int texIndex, int samplerIndex) {
		try {
			SET_TEX.invokeExact(ctx, stage, tex, sampler, texIndex, samplerIndex);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void drawIndexed(long ctx, int prim, int count, boolean type32, long ibuf, long ioff) {
		try {
			DRAW_INDEXED.invokeExact(ctx, prim, count, type32 ? 1 : 0, ibuf, ioff);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void copyBufToTex(long ctx, long buf, long off, int rowBytes, long tex, int level, int x, int y, int w, int h) {
		try {
			COPY_BUF_TO_TEX.invokeExact(ctx, buf, off, rowBytes, tex, level, x, y, w, h);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void copyTex(long ctx, long src, int slevel, int sx, int sy, long dst, int dlevel, int dx, int dy, int w, int h) {
		try {
			COPY_TEX.invokeExact(ctx, src, slevel, sx, sy, dst, dlevel, dx, dy, w, h);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void copyTexToBuf(long ctx, long tex, int level, int x, int y, int w, int h, long buf, long off, int rowBytes) {
		try {
			COPY_TEX_TO_BUF.invokeExact(ctx, tex, level, x, y, w, h, buf, off, rowBytes);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void flushWait(long ctx) {
		try {
			FLUSH_WAIT.invokeExact(ctx);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static boolean present(long ctx, long screen, int w, int h) {
		try {
			return (int) PRESENT.invokeExact(ctx, screen, w, h) != 0;
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	// ---- the 26.x shading (mcshade.m through mm.m) ----

	/** 0 on success; err gets the Metal compiler's message otherwise. */
	static int shadeInit(long ctx, long lutSource, long skySource, MemorySegment err) {
		try {
			return (int) SHADE_INIT.invokeExact(ctx, lutSource, skySource, err.address(), (int) err.byteSize());
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	/** The next ShadeFrame buffer's contents (1024 bytes), now bound for every shaded draw; 0 before shadeInit. */
	static long shadeFrame(long ctx) {
		try {
			return (long) SHADE_FRAME.invokeExact(ctx);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void shadeLut(long ctx) {
		try {
			SHADE_LUT.invokeExact(ctx);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void shadeBind(long ctx) {
		try {
			SHADE_BIND.invokeExact(ctx);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void shadeSky(long ctx) {
		try {
			SHADE_SKY.invokeExact(ctx);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	/** 0 on success. */
	static int shadowInit(long ctx, long source, int resolution, MemorySegment err) {
		try {
			return (int) SHADOW_INIT.invokeExact(ctx, source, resolution, err.address(), (int) err.byteSize());
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	/** 0 on success. source: the clouds' MSL (a C string). */
	static int cloudsInit(long ctx, long source, MemorySegment err) {
		try {
			return (int) CLOUDS_INIT.invokeExact(ctx, source, err.address(), (int) err.byteSize());
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	/** 0 on success. source: the light shafts' MSL (a C string). */
	static int vlInit(long ctx, long source, MemorySegment err) {
		try {
			return (int) VL_INIT.invokeExact(ctx, source, err.address(), (int) err.byteSize());
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	/** 0, or -1 with err. */
	static int vlRender(long ctx, long color, long depth, long params, int bytes, int vw, int vh, int lw, int lh, int flags, MemorySegment err) {
		try {
			return (int) VL_RENDER.invokeExact(ctx, color, depth, params, bytes, vw, vh, lw, lh, flags, err.address(), (int) err.byteSize());
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	/** True if the targets were remade. */
	static boolean cloudsSize(long ctx, int hw, int hh, int mw, int mh, int dw, int dh) {
		try {
			return (int) CLOUDS_SIZE.invokeExact(ctx, hw, hh, mw, mh, dw, dh) != 0;
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void cloudsRender(long ctx, long params, int bytes, int flags) {
		try {
			CLOUDS_RENDER.invokeExact(ctx, params, bytes, flags);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	/** This frame's ShadeLook buffer's contents (1280 bytes, zeroed by shadeFrame); 0 before shadeInit. */
	static long look(long ctx) {
		try {
			return (long) LOOK.invokeExact(ctx);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	/** 0 on success. */
	static int waterInit(long ctx, MemorySegment err) {
		try {
			return (int) WATER_INIT.invokeExact(ctx, err.address(), (int) err.byteSize());
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void waterParams(long ctx, long params) {
		try {
			WATER_PARAMS.invokeExact(ctx, params);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void waterCapture(long ctx, long color, long depth) {
		try {
			WATER_CAPTURE.invokeExact(ctx, color, depth);
		} catch (Throwable t) {
			throw fail(t);
		}
	}

	static void shadowRender(long ctx, int layer, long cascade, long draws, int n, long atlas, float slope, float clamp) {
		try {
			SHADOW_RENDER.invokeExact(ctx, layer, cascade, draws, n, atlas, slope, clamp);
		} catch (Throwable t) {
			throw fail(t);
		}
	}
}
