#!/usr/bin/env python3
# Copyright 2026 mcopt-shade contributors
#
# Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with the
# License. You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0. Unless required by applicable
# law or agreed to in writing, software distributed under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES
# OR CONDITIONS OF ANY KIND, either express or implied. See the License for the specific language governing permissions and
# limitations under the License.
#
# Regenerates src/main/java/mcopt/legacy/mixin/GlStateManagerMixin.java from the game's own GlStateManager (Mojang names,
# as `./gradlew genSources` decompiles it). Every GL-touching static method gets a cancellable HEAD inject that hands its
# arguments to MetalGL's method of the same name; _viewport only records and runs on (the game reads GlStateManager.Viewport).
#
#   python3 tools/gen_glsm_mixin.py path/to/com/mojang/blaze3d/platform/GlStateManager.java
import re
import sys
from pathlib import Path

SKIP = {'setupLevelDiffuseLighting', 'setupGuiFlatDiffuseLighting', 'setupGui3DDiffuseLighting', 'upload',
        'getBoundFramebuffer', 'x', 'y', 'width', 'height'}
DESC = {'int': 'I', 'boolean': 'Z', 'float': 'F', 'double': 'D', 'long': 'J', 'void': 'V', 'int[]': '[I',
        'IntBuffer': 'Ljava/nio/IntBuffer;', 'FloatBuffer': 'Ljava/nio/FloatBuffer;', 'ByteBuffer': 'Ljava/nio/ByteBuffer;',
        'CharSequence': 'Ljava/lang/CharSequence;', 'List<String>': 'Ljava/util/List;', 'String': 'Ljava/lang/String;',
        'NativeImage.Format': 'Lcom/mojang/blaze3d/platform/NativeImage$Format;', 'Consumer<IntBuffer>': 'Ljava/util/function/Consumer;'}
BOX = {'int': 'Integer', 'String': 'String', 'ByteBuffer': 'ByteBuffer'}
HERE = Path(__file__).resolve().parent.parent
OUT = HERE / 'src/main/java/mcopt/legacy/mixin/GlStateManagerMixin.java'

HEADER = '''/*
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
'''


def main(src_path):
    src = Path(src_path).read_text()
    out, seen = [], {}
    for m in re.finditer(r'^\t(public|private) static (\S+) (\w+)\(([^)]*)\) \{', src, re.M):
        vis, ret, name, params = m.groups()
        if name in SKIP or (vis == 'private' and name != '_upload'):
            continue
        ps = []
        for p in [x.strip() for x in params.split(',') if x.strip()]:
            t, n = p.replace('@Nullable ', '').rsplit(' ', 1)
            ps.append((t, n))
        d = '(' + ''.join(DESC[t] for t, _ in ps) + ')' + DESC[ret]
        seen[name] = seen.get(name, 0) + 1
        suffix = '' if seen[name] == 1 else str(seen[name])
        params = ', '.join(f'{t} {n}' for t, n in ps)
        args = ', '.join(n for _, n in ps)
        sep = ', ' if params else ''
        if name == '_viewport':
            out.append(f'''\t@Inject(method = "{name}{d}", at = @At("HEAD"))
\tprivate static void mm${name}({params}{sep}CallbackInfo ci) {{
\t\tif (MetalGL.active) MetalGL.{name}({args});
\t}}
''')
        elif ret == 'void':
            out.append(f'''\t@Inject(method = "{name}{d}", at = @At("HEAD"), cancellable = true)
\tprivate static void mm${name}{suffix}({params}{sep}CallbackInfo ci) {{
\t\tif (MetalGL.active) {{
\t\t\tMetalGL.{name}({args});
\t\t\tci.cancel();
\t\t}}
\t}}
''')
        else:
            out.append(f'''\t@Inject(method = "{name}{d}", at = @At("HEAD"), cancellable = true)
\tprivate static void mm${name}{suffix}({params}{sep}CallbackInfoReturnable<{BOX[ret]}> cir) {{
\t\tif (MetalGL.active) cir.setReturnValue(MetalGL.{name}({args}));
\t}}
''')
    OUT.write_text(HEADER + '\n'.join(out) + '}\n')
    print(f'{len(out)} injects -> {OUT}')


if __name__ == '__main__':
    if len(sys.argv) != 2:
        sys.exit('usage: gen_glsm_mixin.py path/to/GlStateManager.java')
    main(sys.argv[1])
