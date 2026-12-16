/*
 * Copyright 2026 mcopt-shade contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
 * License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
 * law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
 * OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
 * limitations under the License.
 */
package mcopt.legacy.mixin;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.List;
import java.util.function.Consumer;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import mcopt.legacy.MetalGL;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Every GL call Minecraft 1.20.1 makes goes through GlStateManager (only Window, GlDebug and TimerQuery call GL themselves,
 * and none of them draw). With Metal running, each method hands its arguments to MetalGL's method of the same name and skips
 * GL. _viewport alone also runs on, so GlStateManager.Viewport keeps the values the game reads back. Generated from the
 * 1.20.1 signatures by tools/gen_glsm_mixin.py.
 */
@Mixin(GlStateManager.class)
public abstract class GlStateManagerMixin {
	@Inject(method = "_disableScissorTest()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_disableScissorTest(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._disableScissorTest();
			ci.cancel();
		}
	}

	@Inject(method = "_enableScissorTest()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_enableScissorTest(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._enableScissorTest();
			ci.cancel();
		}
	}

	@Inject(method = "_scissorBox(IIII)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_scissorBox(int i, int j, int k, int l, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._scissorBox(i, j, k, l);
			ci.cancel();
		}
	}

	@Inject(method = "_disableDepthTest()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_disableDepthTest(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._disableDepthTest();
			ci.cancel();
		}
	}

	@Inject(method = "_enableDepthTest()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_enableDepthTest(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._enableDepthTest();
			ci.cancel();
		}
	}

	@Inject(method = "_depthFunc(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_depthFunc(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._depthFunc(i);
			ci.cancel();
		}
	}

	@Inject(method = "_depthMask(Z)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_depthMask(boolean bl, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._depthMask(bl);
			ci.cancel();
		}
	}

	@Inject(method = "_disableBlend()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_disableBlend(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._disableBlend();
			ci.cancel();
		}
	}

	@Inject(method = "_enableBlend()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_enableBlend(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._enableBlend();
			ci.cancel();
		}
	}

	@Inject(method = "_blendFunc(II)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_blendFunc(int i, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._blendFunc(i, j);
			ci.cancel();
		}
	}

	@Inject(method = "_blendFuncSeparate(IIII)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_blendFuncSeparate(int i, int j, int k, int l, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._blendFuncSeparate(i, j, k, l);
			ci.cancel();
		}
	}

	@Inject(method = "_blendEquation(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_blendEquation(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._blendEquation(i);
			ci.cancel();
		}
	}

	@Inject(method = "glGetProgrami(II)I", at = @At("HEAD"), cancellable = true)
	private static void mm$glGetProgrami(int i, int j, CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL.glGetProgrami(i, j));
	}

	@Inject(method = "glAttachShader(II)V", at = @At("HEAD"), cancellable = true)
	private static void mm$glAttachShader(int i, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL.glAttachShader(i, j);
			ci.cancel();
		}
	}

	@Inject(method = "glDeleteShader(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$glDeleteShader(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL.glDeleteShader(i);
			ci.cancel();
		}
	}

	@Inject(method = "glCreateShader(I)I", at = @At("HEAD"), cancellable = true)
	private static void mm$glCreateShader(int i, CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL.glCreateShader(i));
	}

	@Inject(method = "glShaderSource(ILjava/util/List;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$glShaderSource(int i, List<String> list, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL.glShaderSource(i, list);
			ci.cancel();
		}
	}

	@Inject(method = "glCompileShader(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$glCompileShader(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL.glCompileShader(i);
			ci.cancel();
		}
	}

	@Inject(method = "glGetShaderi(II)I", at = @At("HEAD"), cancellable = true)
	private static void mm$glGetShaderi(int i, int j, CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL.glGetShaderi(i, j));
	}

	@Inject(method = "_glUseProgram(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUseProgram(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUseProgram(i);
			ci.cancel();
		}
	}

	@Inject(method = "glCreateProgram()I", at = @At("HEAD"), cancellable = true)
	private static void mm$glCreateProgram(CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL.glCreateProgram());
	}

	@Inject(method = "glDeleteProgram(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$glDeleteProgram(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL.glDeleteProgram(i);
			ci.cancel();
		}
	}

	@Inject(method = "glLinkProgram(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$glLinkProgram(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL.glLinkProgram(i);
			ci.cancel();
		}
	}

	@Inject(method = "_glGetUniformLocation(ILjava/lang/CharSequence;)I", at = @At("HEAD"), cancellable = true)
	private static void mm$_glGetUniformLocation(int i, CharSequence charSequence, CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._glGetUniformLocation(i, charSequence));
	}

	@Inject(method = "_glUniform1(ILjava/nio/IntBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniform1(int i, IntBuffer intBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniform1(i, intBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniform1i(II)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniform1i(int i, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniform1i(i, j);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniform1(ILjava/nio/FloatBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniform12(int i, FloatBuffer floatBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniform1(i, floatBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniform2(ILjava/nio/IntBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniform2(int i, IntBuffer intBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniform2(i, intBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniform2(ILjava/nio/FloatBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniform22(int i, FloatBuffer floatBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniform2(i, floatBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniform3(ILjava/nio/IntBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniform3(int i, IntBuffer intBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniform3(i, intBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniform3(ILjava/nio/FloatBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniform32(int i, FloatBuffer floatBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniform3(i, floatBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniform4(ILjava/nio/IntBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniform4(int i, IntBuffer intBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniform4(i, intBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniform4(ILjava/nio/FloatBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniform42(int i, FloatBuffer floatBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniform4(i, floatBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniformMatrix2(IZLjava/nio/FloatBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniformMatrix2(int i, boolean bl, FloatBuffer floatBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniformMatrix2(i, bl, floatBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniformMatrix3(IZLjava/nio/FloatBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniformMatrix3(int i, boolean bl, FloatBuffer floatBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniformMatrix3(i, bl, floatBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glUniformMatrix4(IZLjava/nio/FloatBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUniformMatrix4(int i, boolean bl, FloatBuffer floatBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUniformMatrix4(i, bl, floatBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_glGetAttribLocation(ILjava/lang/CharSequence;)I", at = @At("HEAD"), cancellable = true)
	private static void mm$_glGetAttribLocation(int i, CharSequence charSequence, CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._glGetAttribLocation(i, charSequence));
	}

	@Inject(method = "_glBindAttribLocation(IILjava/lang/CharSequence;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glBindAttribLocation(int i, int j, CharSequence charSequence, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glBindAttribLocation(i, j, charSequence);
			ci.cancel();
		}
	}

	@Inject(method = "_glGenBuffers()I", at = @At("HEAD"), cancellable = true)
	private static void mm$_glGenBuffers(CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._glGenBuffers());
	}

	@Inject(method = "_glGenVertexArrays()I", at = @At("HEAD"), cancellable = true)
	private static void mm$_glGenVertexArrays(CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._glGenVertexArrays());
	}

	@Inject(method = "_glBindBuffer(II)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glBindBuffer(int i, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glBindBuffer(i, j);
			ci.cancel();
		}
	}

	@Inject(method = "_glBindVertexArray(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glBindVertexArray(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glBindVertexArray(i);
			ci.cancel();
		}
	}

	@Inject(method = "_glBufferData(ILjava/nio/ByteBuffer;I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glBufferData(int i, ByteBuffer byteBuffer, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glBufferData(i, byteBuffer, j);
			ci.cancel();
		}
	}

	@Inject(method = "_glBufferData(IJI)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glBufferData2(int i, long l, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glBufferData(i, l, j);
			ci.cancel();
		}
	}

	@Inject(method = "_glMapBuffer(II)Ljava/nio/ByteBuffer;", at = @At("HEAD"), cancellable = true)
	private static void mm$_glMapBuffer(int i, int j, CallbackInfoReturnable<ByteBuffer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._glMapBuffer(i, j));
	}

	@Inject(method = "_glUnmapBuffer(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glUnmapBuffer(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glUnmapBuffer(i);
			ci.cancel();
		}
	}

	@Inject(method = "_glDeleteBuffers(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glDeleteBuffers(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glDeleteBuffers(i);
			ci.cancel();
		}
	}

	@Inject(method = "_glCopyTexSubImage2D(IIIIIIII)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glCopyTexSubImage2D(int i, int j, int k, int l, int m, int n, int o, int p, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glCopyTexSubImage2D(i, j, k, l, m, n, o, p);
			ci.cancel();
		}
	}

	@Inject(method = "_glDeleteVertexArrays(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glDeleteVertexArrays(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glDeleteVertexArrays(i);
			ci.cancel();
		}
	}

	@Inject(method = "_glBindFramebuffer(II)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glBindFramebuffer(int i, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glBindFramebuffer(i, j);
			ci.cancel();
		}
	}

	@Inject(method = "_glBlitFrameBuffer(IIIIIIIIII)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glBlitFrameBuffer(int i, int j, int k, int l, int m, int n, int o, int p, int q, int r, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glBlitFrameBuffer(i, j, k, l, m, n, o, p, q, r);
			ci.cancel();
		}
	}

	@Inject(method = "_glBindRenderbuffer(II)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glBindRenderbuffer(int i, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glBindRenderbuffer(i, j);
			ci.cancel();
		}
	}

	@Inject(method = "_glDeleteRenderbuffers(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glDeleteRenderbuffers(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glDeleteRenderbuffers(i);
			ci.cancel();
		}
	}

	@Inject(method = "_glDeleteFramebuffers(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glDeleteFramebuffers(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glDeleteFramebuffers(i);
			ci.cancel();
		}
	}

	@Inject(method = "glGenFramebuffers()I", at = @At("HEAD"), cancellable = true)
	private static void mm$glGenFramebuffers(CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL.glGenFramebuffers());
	}

	@Inject(method = "glGenRenderbuffers()I", at = @At("HEAD"), cancellable = true)
	private static void mm$glGenRenderbuffers(CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL.glGenRenderbuffers());
	}

	@Inject(method = "_glRenderbufferStorage(IIII)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glRenderbufferStorage(int i, int j, int k, int l, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glRenderbufferStorage(i, j, k, l);
			ci.cancel();
		}
	}

	@Inject(method = "_glFramebufferRenderbuffer(IIII)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glFramebufferRenderbuffer(int i, int j, int k, int l, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glFramebufferRenderbuffer(i, j, k, l);
			ci.cancel();
		}
	}

	@Inject(method = "glCheckFramebufferStatus(I)I", at = @At("HEAD"), cancellable = true)
	private static void mm$glCheckFramebufferStatus(int i, CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL.glCheckFramebufferStatus(i));
	}

	@Inject(method = "_glFramebufferTexture2D(IIIII)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glFramebufferTexture2D(int i, int j, int k, int l, int m, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glFramebufferTexture2D(i, j, k, l, m);
			ci.cancel();
		}
	}

	@Inject(method = "glActiveTexture(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$glActiveTexture(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL.glActiveTexture(i);
			ci.cancel();
		}
	}

	@Inject(method = "glBlendFuncSeparate(IIII)V", at = @At("HEAD"), cancellable = true)
	private static void mm$glBlendFuncSeparate(int i, int j, int k, int l, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL.glBlendFuncSeparate(i, j, k, l);
			ci.cancel();
		}
	}

	@Inject(method = "glGetShaderInfoLog(II)Ljava/lang/String;", at = @At("HEAD"), cancellable = true)
	private static void mm$glGetShaderInfoLog(int i, int j, CallbackInfoReturnable<String> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL.glGetShaderInfoLog(i, j));
	}

	@Inject(method = "glGetProgramInfoLog(II)Ljava/lang/String;", at = @At("HEAD"), cancellable = true)
	private static void mm$glGetProgramInfoLog(int i, int j, CallbackInfoReturnable<String> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL.glGetProgramInfoLog(i, j));
	}

	@Inject(method = "_enableCull()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_enableCull(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._enableCull();
			ci.cancel();
		}
	}

	@Inject(method = "_disableCull()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_disableCull(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._disableCull();
			ci.cancel();
		}
	}

	@Inject(method = "_polygonMode(II)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_polygonMode(int i, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._polygonMode(i, j);
			ci.cancel();
		}
	}

	@Inject(method = "_enablePolygonOffset()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_enablePolygonOffset(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._enablePolygonOffset();
			ci.cancel();
		}
	}

	@Inject(method = "_disablePolygonOffset()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_disablePolygonOffset(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._disablePolygonOffset();
			ci.cancel();
		}
	}

	@Inject(method = "_polygonOffset(FF)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_polygonOffset(float f, float g, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._polygonOffset(f, g);
			ci.cancel();
		}
	}

	@Inject(method = "_enableColorLogicOp()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_enableColorLogicOp(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._enableColorLogicOp();
			ci.cancel();
		}
	}

	@Inject(method = "_disableColorLogicOp()V", at = @At("HEAD"), cancellable = true)
	private static void mm$_disableColorLogicOp(CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._disableColorLogicOp();
			ci.cancel();
		}
	}

	@Inject(method = "_logicOp(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_logicOp(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._logicOp(i);
			ci.cancel();
		}
	}

	@Inject(method = "_activeTexture(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_activeTexture(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._activeTexture(i);
			ci.cancel();
		}
	}

	@Inject(method = "_texParameter(IIF)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_texParameter(int i, int j, float f, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._texParameter(i, j, f);
			ci.cancel();
		}
	}

	@Inject(method = "_texParameter(III)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_texParameter2(int i, int j, int k, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._texParameter(i, j, k);
			ci.cancel();
		}
	}

	@Inject(method = "_getTexLevelParameter(III)I", at = @At("HEAD"), cancellable = true)
	private static void mm$_getTexLevelParameter(int i, int j, int k, CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._getTexLevelParameter(i, j, k));
	}

	@Inject(method = "_genTexture()I", at = @At("HEAD"), cancellable = true)
	private static void mm$_genTexture(CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._genTexture());
	}

	@Inject(method = "_genTextures([I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_genTextures(int[] is, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._genTextures(is);
			ci.cancel();
		}
	}

	@Inject(method = "_deleteTexture(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_deleteTexture(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._deleteTexture(i);
			ci.cancel();
		}
	}

	@Inject(method = "_deleteTextures([I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_deleteTextures(int[] is, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._deleteTextures(is);
			ci.cancel();
		}
	}

	@Inject(method = "_bindTexture(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_bindTexture(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._bindTexture(i);
			ci.cancel();
		}
	}

	@Inject(method = "_getActiveTexture()I", at = @At("HEAD"), cancellable = true)
	private static void mm$_getActiveTexture(CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._getActiveTexture());
	}

	@Inject(method = "_texImage2D(IIIIIIIILjava/nio/IntBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_texImage2D(int i, int j, int k, int l, int m, int n, int o, int p, IntBuffer intBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._texImage2D(i, j, k, l, m, n, o, p, intBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_texSubImage2D(IIIIIIIIJ)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_texSubImage2D(int i, int j, int k, int l, int m, int n, int o, int p, long q, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._texSubImage2D(i, j, k, l, m, n, o, p, q);
			ci.cancel();
		}
	}

	@Inject(method = "_upload(IIIIILcom/mojang/blaze3d/platform/NativeImage$Format;Ljava/nio/IntBuffer;Ljava/util/function/Consumer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_upload(int i, int j, int k, int l, int m, NativeImage.Format format, IntBuffer intBuffer, Consumer<IntBuffer> consumer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._upload(i, j, k, l, m, format, intBuffer, consumer);
			ci.cancel();
		}
	}

	@Inject(method = "_getTexImage(IIIIJ)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_getTexImage(int i, int j, int k, int l, long m, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._getTexImage(i, j, k, l, m);
			ci.cancel();
		}
	}

	@Inject(method = "_viewport(IIII)V", at = @At("HEAD"))
	private static void mm$_viewport(int i, int j, int k, int l, CallbackInfo ci) {
		if (MetalGL.active) MetalGL._viewport(i, j, k, l);
	}

	@Inject(method = "_colorMask(ZZZZ)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_colorMask(boolean bl, boolean bl2, boolean bl3, boolean bl4, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._colorMask(bl, bl2, bl3, bl4);
			ci.cancel();
		}
	}

	@Inject(method = "_stencilFunc(III)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_stencilFunc(int i, int j, int k, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._stencilFunc(i, j, k);
			ci.cancel();
		}
	}

	@Inject(method = "_stencilMask(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_stencilMask(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._stencilMask(i);
			ci.cancel();
		}
	}

	@Inject(method = "_stencilOp(III)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_stencilOp(int i, int j, int k, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._stencilOp(i, j, k);
			ci.cancel();
		}
	}

	@Inject(method = "_clearDepth(D)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_clearDepth(double d, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._clearDepth(d);
			ci.cancel();
		}
	}

	@Inject(method = "_clearColor(FFFF)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_clearColor(float f, float g, float h, float i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._clearColor(f, g, h, i);
			ci.cancel();
		}
	}

	@Inject(method = "_clearStencil(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_clearStencil(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._clearStencil(i);
			ci.cancel();
		}
	}

	@Inject(method = "_clear(IZ)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_clear(int i, boolean bl, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._clear(i, bl);
			ci.cancel();
		}
	}

	@Inject(method = "_glDrawPixels(IIIIJ)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_glDrawPixels(int i, int j, int k, int l, long m, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._glDrawPixels(i, j, k, l, m);
			ci.cancel();
		}
	}

	@Inject(method = "_vertexAttribPointer(IIIZIJ)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_vertexAttribPointer(int i, int j, int k, boolean bl, int l, long m, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._vertexAttribPointer(i, j, k, bl, l, m);
			ci.cancel();
		}
	}

	@Inject(method = "_vertexAttribIPointer(IIIIJ)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_vertexAttribIPointer(int i, int j, int k, int l, long m, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._vertexAttribIPointer(i, j, k, l, m);
			ci.cancel();
		}
	}

	@Inject(method = "_enableVertexAttribArray(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_enableVertexAttribArray(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._enableVertexAttribArray(i);
			ci.cancel();
		}
	}

	@Inject(method = "_disableVertexAttribArray(I)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_disableVertexAttribArray(int i, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._disableVertexAttribArray(i);
			ci.cancel();
		}
	}

	@Inject(method = "_drawElements(IIIJ)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_drawElements(int i, int j, int k, long l, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._drawElements(i, j, k, l);
			ci.cancel();
		}
	}

	@Inject(method = "_pixelStore(II)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_pixelStore(int i, int j, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._pixelStore(i, j);
			ci.cancel();
		}
	}

	@Inject(method = "_readPixels(IIIIIILjava/nio/ByteBuffer;)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_readPixels(int i, int j, int k, int l, int m, int n, ByteBuffer byteBuffer, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._readPixels(i, j, k, l, m, n, byteBuffer);
			ci.cancel();
		}
	}

	@Inject(method = "_readPixels(IIIIIIJ)V", at = @At("HEAD"), cancellable = true)
	private static void mm$_readPixels2(int i, int j, int k, int l, int m, int n, long o, CallbackInfo ci) {
		if (MetalGL.active) {
			MetalGL._readPixels(i, j, k, l, m, n, o);
			ci.cancel();
		}
	}

	@Inject(method = "_getError()I", at = @At("HEAD"), cancellable = true)
	private static void mm$_getError(CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._getError());
	}

	@Inject(method = "_getString(I)Ljava/lang/String;", at = @At("HEAD"), cancellable = true)
	private static void mm$_getString(int i, CallbackInfoReturnable<String> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._getString(i));
	}

	@Inject(method = "_getInteger(I)I", at = @At("HEAD"), cancellable = true)
	private static void mm$_getInteger(int i, CallbackInfoReturnable<Integer> cir) {
		if (MetalGL.active) cir.setReturnValue(MetalGL._getInteger(i));
	}
}
