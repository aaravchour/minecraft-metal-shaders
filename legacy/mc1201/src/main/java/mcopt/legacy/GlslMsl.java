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

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import static org.lwjgl.system.MemoryUtil.NULL;
import static org.lwjgl.util.shaderc.Shaderc.*;
import static org.lwjgl.util.spvc.Spvc.*;

/**
 * A GL program's two GLSL 150 stages, as the game hands them to glShaderSource, to Metal Shading Language.
 * <p>
 * GL lets a program keep loose uniforms, unnumbered inputs and outputs, and sampler units chosen at run time; Vulkan-style
 * GLSL (what shaderc turns into SPIR-V for SPIRV-Cross) does not. So each stage is rewritten first: its loose uniforms become
 * one std140 block (binding 0 in that stage), every sampler gets a binding from a program-wide numbering (the same in both
 * stages, so a name keeps its Metal texture and sampler index), attributes take the locations glBindAttribLocation gave them,
 * and varyings are numbered by name, so the stages always agree. SPIRV-Cross then keeps those bindings as Metal indices
 * (decoration binding), flips clip-space y and moves depth from GL's [-1, 1] to Metal's [0, 1]. The block layouts come back
 * from SPIRV-Cross's reflection, so the uniform values the game sets can be packed exactly as the shader reads them.
 */
final class GlslMsl {
	static final int MAX_SAMPLERS = 16;

	/** One member of a stage's uniform block. */
	record Member(String name, int offset, boolean integer, int vecSize, int columns, int arraySize, int arrayStride, int matrixStride) {
	}

	/** A stage's uniform block (Metal buffer 0 of that stage); size in bytes. */
	record Block(int size, List<Member> members) {
	}

	/** What the program needs at draw time. Attribute and varying locations, sampler bindings, the two blocks. */
	record Result(String vsMsl, String fsMsl, Map<String, Integer> attributes, Map<String, String> attributeTypes,
	              Map<String, Integer> samplers, Block vsBlock, Block fsBlock, List<String> samplersVs, List<String> samplersFs,
	              boolean shaded) {
	}

	static final class Failure extends Exception {
		Failure(String message) {
			super(message);
		}
	}

	private static final Pattern VERSION = Pattern.compile("^[ \\t]*#version[^\\n]*$", Pattern.MULTILINE);
	private static final Pattern UNIFORM = Pattern.compile(
		"^[ \\t]*uniform[ \\t]+(?:(?:lowp|mediump|highp)[ \\t]+)?(\\w+)[ \\t]+([^;]+);", Pattern.MULTILINE);
	private static final Pattern IO = Pattern.compile(
		"^[ \\t]*((?:(?:flat|smooth|noperspective|centroid)[ \\t]+)*)(in|out)[ \\t]+(?:(?:lowp|mediump|highp)[ \\t]+)?(\\w+)[ \\t]+(\\w+)[ \\t]*(\\[[ \\t]*\\d+[ \\t]*\\])?[ \\t]*;",
		Pattern.MULTILINE);
	private static final Pattern NAME = Pattern.compile("(\\w+)\\s*(\\[\\s*(\\d+)\\s*\\])?\\s*(=.*)?");

	private GlslMsl() {
	}

	/**
	 * @param bound the attribute locations given with glBindAttribLocation before the link
	 * @param shadeCommon the 26.x shade_common.metal to light the chunk shaders with (ShadeTerrain), or null for none
	 */
	static Result translate(String vs, String fs, Map<String, Integer> bound, String shadeCommon) throws Failure {
		String[] shaded = shadeCommon != null ? ShadeTerrain.patchGlsl(vs, fs) : null;
		if (shaded != null) {
			vs = shaded[0];
			fs = shaded[1];
		}
		// sampler bindings and varying locations, program-wide
		Map<String, Integer> samplers = new LinkedHashMap<>();
		for (String src : new String[] {vs, fs}) {
			Matcher m = UNIFORM.matcher(src);
			while (m.find()) {
				if (!isSampler(m.group(1))) continue;
				for (String part : m.group(2).split(",")) {
					Matcher n = NAME.matcher(part.trim());
					if (n.matches() && !samplers.containsKey(n.group(1))) samplers.put(n.group(1), samplers.size());
				}
			}
		}
		if (samplers.size() > MAX_SAMPLERS) throw new Failure("more than " + MAX_SAMPLERS + " samplers");

		Map<String, Integer> varyings = new LinkedHashMap<>();
		Map<String, Integer> attributes = new LinkedHashMap<>();
		Map<String, String> attributeTypes = new LinkedHashMap<>();
		List<String> samplersVs = new ArrayList<>(), samplersFs = new ArrayList<>();
		String vs2 = rewrite(vs, true, bound, attributes, attributeTypes, varyings, samplers, samplersVs);
		String fs2 = rewrite(fs, false, bound, attributes, attributeTypes, varyings, samplers, samplersFs);

		Block[] blocks = new Block[2];
		String vsMsl = toMsl(vs2, true, blocks, 0);
		String fsMsl = toMsl(fs2, false, blocks, 1);
		if (shaded != null) fsMsl = ShadeTerrain.patchMsl(fsMsl, shadeCommon, ShadeTerrain.isChunk(vs) ? Shade1201.waterLibrary() : null);
		return new Result(vsMsl, fsMsl, attributes, attributeTypes, samplers, blocks[0], blocks[1], samplersVs, samplersFs, shaded != null);
	}

	private static boolean isSampler(String type) {
		return type.startsWith("sampler") || type.startsWith("isampler") || type.startsWith("usampler");
	}

	private static String rewrite(String src, boolean vertex, Map<String, Integer> bound, Map<String, Integer> attributes,
	                              Map<String, String> attributeTypes, Map<String, Integer> varyings, Map<String, Integer> samplers,
	                              List<String> stageSamplers) {
		StringBuilder block = new StringBuilder();
		// loose uniforms out, samplers numbered
		StringBuilder out = new StringBuilder();
		Matcher m = UNIFORM.matcher(src);
		int last = 0;
		while (m.find()) {
			out.append(src, last, m.start());
			last = m.end();
			String type = m.group(1);
			if (isSampler(type)) {
				StringBuilder decl = new StringBuilder();
				for (String part : m.group(2).split(",")) {
					Matcher n = NAME.matcher(part.trim());
					if (!n.matches()) continue;
					String name = n.group(1);
					stageSamplers.add(name);
					decl.append("layout(binding = ").append(samplers.get(name)).append(") uniform ").append(type).append(' ').append(name).append(";\n");
				}
				out.append(decl);
			} else {
				for (String part : m.group(2).split(",")) {
					Matcher n = NAME.matcher(part.trim());
					if (!n.matches()) continue;
					block.append('\t').append(type).append(' ').append(n.group(1));
					if (n.group(2) != null) block.append('[').append(n.group(3)).append(']');
					block.append(";\n");
				}
			}
		}
		out.append(src.substring(last));
		src = out.toString();

		// inputs and outputs numbered
		out = new StringBuilder();
		m = IO.matcher(src);
		last = 0;
		int nextFragOut = 0;
		while (m.find()) {
			out.append(src, last, m.start());
			last = m.end();
			String qual = m.group(1), dir = m.group(2), type = m.group(3), name = m.group(4), arr = m.group(5) == null ? "" : m.group(5);
			int loc;
			if (vertex && dir.equals("in")) {
				Integer b = bound.get(name);
				loc = b != null ? b : -1;
				if (loc < 0) {
					loc = 0;
					while (attributes.containsValue(loc) || bound.containsValue(loc)) loc++;
				}
				attributes.put(name, loc);
				attributeTypes.put(name, type);
			} else if (!vertex && dir.equals("out")) {
				loc = nextFragOut++;
			} else {
				Integer v = varyings.get(name);
				if (v == null) {
					v = 0;
					for (int x : varyings.values()) v = Math.max(v, x + slots(type, arr));
					varyings.put(name, v);
				}
				loc = v;
			}
			out.append("layout(location = ").append(loc).append(") ").append(qual).append(dir).append(' ').append(type).append(' ')
				.append(name).append(arr).append(';');
		}
		out.append(src.substring(last));
		src = out.toString();

		// the version and the block go right after #version
		String header = "#version 450\n"
			+ (vertex ? "#define gl_VertexID gl_VertexIndex\n#define gl_InstanceID gl_InstanceIndex\n" : "")
			+ (block.length() > 0 ? "layout(std140, binding = 0) uniform McUniforms {\n" + block + "};\n" : "");
		Matcher v = VERSION.matcher(src);
		if (v.find()) {
			src = src.substring(0, v.start()) + header + src.substring(v.end());
		} else {
			src = header + src;
		}
		return src;
	}

	/** Locations a varying takes: 1, or one per column / element. */
	private static int slots(String type, String arr) {
		int n = 1;
		if (type.startsWith("mat")) n = type.length() > 3 ? Character.getNumericValue(type.charAt(3)) : 4;
		if (!arr.isEmpty()) n *= Integer.parseInt(arr.replaceAll("[^0-9]", ""));
		return Math.max(1, n);
	}

	private static String toMsl(String glsl, boolean vertex, Block[] blocks, int slot) throws Failure {
		ByteBuffer spirv = compileSpirv(glsl, vertex);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer pp = stack.mallocPointer(1);
			check(spvc_context_create(pp), 0, "context");
			long context = pp.get(0);
			try {
				IntBuffer words = spirv.asIntBuffer();
				check(spvc_context_parse_spirv(context, words, words.remaining(), pp), context, "parse");
				long ir = pp.get(0);
				check(spvc_context_create_compiler(context, SPVC_BACKEND_MSL, ir, SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, pp), context, "compiler");
				long compiler = pp.get(0);
				check(spvc_compiler_create_compiler_options(compiler, pp), context, "options");
				long options = pp.get(0);
				spvc_compiler_options_set_uint(options, SPVC_COMPILER_OPTION_MSL_VERSION, 20400);
				spvc_compiler_options_set_uint(options, SPVC_COMPILER_OPTION_MSL_PLATFORM, SPVC_MSL_PLATFORM_MACOS);
				spvc_compiler_options_set_bool(options, SPVC_COMPILER_OPTION_MSL_ENABLE_DECORATION_BINDING, true);
				if (vertex) {
					spvc_compiler_options_set_bool(options, SPVC_COMPILER_OPTION_FLIP_VERTEX_Y, true);
					spvc_compiler_options_set_bool(options, SPVC_COMPILER_OPTION_FIXUP_DEPTH_CONVENTION, true);
				}
				check(spvc_compiler_install_compiler_options(compiler, options), context, "install options");
				blocks[slot] = reflectBlock(compiler, context, stack);
				PointerBuffer src = stack.mallocPointer(1);
				check(spvc_compiler_compile(compiler, src), context, "compile");
				return org.lwjgl.system.MemoryUtil.memUTF8(src.get(0));
			} finally {
				spvc_context_destroy(context);
			}
		}
	}

	private static Block reflectBlock(long compiler, long context, MemoryStack stack) throws Failure {
		PointerBuffer pp = stack.mallocPointer(1);
		check(spvc_compiler_create_shader_resources(compiler, pp), context, "resources");
		long resources = pp.get(0);
		PointerBuffer list = stack.mallocPointer(1);
		PointerBuffer count = stack.mallocPointer(1);
		check(spvc_resources_get_resource_list_for_type(resources, SPVC_RESOURCE_TYPE_UNIFORM_BUFFER, list, count), context, "ubos");
		int n = (int) count.get(0);
		if (n == 0) return null;
		SpvcReflectedResource.Buffer res = SpvcReflectedResource.create(list.get(0), n);
		for (int i = 0; i < n; i++) {
			SpvcReflectedResource r = res.get(i);
			if (spvc_compiler_get_decoration(compiler, r.id(), 33 /* SpvDecorationBinding */) != 0) continue;
			int typeId = r.base_type_id();
			long type = spvc_compiler_get_type_handle(compiler, typeId);
			PointerBuffer size = stack.mallocPointer(1);
			check(spvc_compiler_get_declared_struct_size(compiler, type, size), context, "struct size");
			int members = spvc_type_get_num_member_types(type);
			List<Member> out = new ArrayList<>(members);
			IntBuffer v = stack.mallocInt(1);
			for (int j = 0; j < members; j++) {
				String name = spvc_compiler_get_member_name(compiler, typeId, j);
				int memberTypeId = spvc_type_get_member_type(type, j);
				long mt = spvc_compiler_get_type_handle(compiler, memberTypeId);
				check(spvc_compiler_type_struct_member_offset(compiler, type, j, v), context, "offset");
				int offset = v.get(0);
				int base = spvc_type_get_basetype(mt);
				boolean integer = base == SPVC_BASETYPE_INT32 || base == SPVC_BASETYPE_UINT32 || base == SPVC_BASETYPE_BOOLEAN;
				int arraySize = 1, arrayStride = 0, matrixStride = 0;
				if (spvc_type_get_num_array_dimensions(mt) > 0) {
					arraySize = spvc_type_get_array_dimension(mt, 0);
					check(spvc_compiler_type_struct_member_array_stride(compiler, type, j, v), context, "array stride");
					arrayStride = v.get(0);
				}
				int columns = spvc_type_get_columns(mt);
				if (columns > 1) {
					check(spvc_compiler_type_struct_member_matrix_stride(compiler, type, j, v), context, "matrix stride");
					matrixStride = v.get(0);
				}
				out.add(new Member(name, offset, integer, spvc_type_get_vector_size(mt), columns, arraySize, arrayStride, matrixStride));
			}
			return new Block((int) size.get(0), out);
		}
		return null;
	}

	private static ByteBuffer compileSpirv(String glsl, boolean vertex) throws Failure {
		long compiler = shaderc_compiler_initialize();
		long options = shaderc_compile_options_initialize();
		long result = NULL;
		try {
			shaderc_compile_options_set_source_language(options, shaderc_source_language_glsl);
			shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_0);
			shaderc_compile_options_set_auto_map_locations(options, true);
			shaderc_compile_options_set_auto_bind_uniforms(options, true);
			shaderc_compile_options_set_optimization_level(options, shaderc_optimization_level_zero);
			result = shaderc_compile_into_spv(compiler, glsl, vertex ? shaderc_vertex_shader : shaderc_fragment_shader,
				vertex ? "game.vsh" : "game.fsh", "main", options);
			if (result == NULL || shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success) {
				String msg = result == NULL ? "shaderc failed" : shaderc_result_get_error_message(result);
				throw new Failure((vertex ? "vertex: " : "fragment: ") + msg + "\n--- rewritten source ---\n" + glsl);
			}
			ByteBuffer bytes = shaderc_result_get_bytes(result);
			ByteBuffer copy = ByteBuffer.allocateDirect(bytes.remaining()).order(bytes.order());
			copy.put(bytes).flip();
			return copy;
		} finally {
			if (result != NULL) shaderc_result_release(result);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}

	private static void check(int code, long context, String step) throws Failure {
		if (code != SPVC_SUCCESS) {
			throw new Failure("SPIRV-Cross " + step + " failed: " + (context != 0 ? spvc_context_get_last_error_string(context) : code));
		}
	}
}
