package io.github.imcinq.puremetal.backend;

import com.mojang.blaze3d.pipeline.PipelineBuilder;
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDebugOptions;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

/**
 * Drives Minecraft's own frontend, animation pipelines and uniform blocks through the real renderer, the way TextureAtlas.uploadAnimationFrames
 * does, and writes the atlas to a file. test_sprite_scratch.py runs it with PUREMETAL_SPRITE_SCRATCH 0 and 1 and compares the files.
 * Arguments: the native library, the output file, and whether the scratch must have been used.
 */
public final class TestSpriteScratchPass {
    private static final int W = 2048;
    private static final int H = 1024;

    static void check(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static String resource(final Identifier id, final String directory, final String extension) {
        String path = "/assets/" + id.getNamespace() + "/shaders/" + directory + id.getPath() + extension;
        try (var in = RenderPipelines.class.getResourceAsStream(path)) {
            check(in != null, "missing " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static Object field(final Object owner, final String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    public static void main(final String[] args) throws Exception {
        // Settings are read from the loader's game folder, which only a launched game has.
        for (String name : new String[] {"gameDir", "configDir"}) {
            Field directory = net.fabricmc.loader.impl.FabricLoaderImpl.class.getDeclaredField(name);
            directory.setAccessible(true);
            directory.set(net.fabricmc.loader.impl.FabricLoaderImpl.INSTANCE, Files.createTempDirectory("pm-sprites"));
        }
        // MetalNative.load() copies the library into a game folder; bind the built one directly instead.
        Field lookup = MetalNative.class.getDeclaredField("lookup");
        lookup.setAccessible(true);
        lookup.set(null, SymbolLookup.libraryLookup(Path.of(args[0]), Arena.global()));
        Method bind = MetalNative.class.getDeclaredMethod("bind");
        bind.setAccessible(true);
        bind.invoke(null);

        GpuDebugOptions options = new GpuDebugOptions(0, false, false, false, false);
        MetalDevice backend = new MetalDevice(MetalNative.deviceCreate(0, 0), options);
        FrontendGpuDevice device = new FrontendGpuDevice(backend, options);
        ShaderSource source = new ShaderSource() {
            @Override
            public String getShader(final Identifier id, final ShaderType type) {
                return resource(id, "", type == ShaderType.VERTEX ? ".vsh" : ".fsh");
            }

            @Override
            public ShaderSource.CachedIncludeSource getInclude(final Identifier id) {
                return ShaderSource.CachedIncludeSource.create(id, resource(id, "include/", ""));
            }

            @Override
            public void close() {
            }
        };
        PipelineCache pipelines = new PipelineCache(new PipelineBuilder(device), source);
        CommandEncoder encoder = device.createCommandEncoder();
        GpuSampler sampler = device.createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.NEAREST, FilterMode.NEAREST, 1, OptionalDouble.empty());
        int all = GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT;
        GpuTexture atlas = device.createTexture(() -> "atlas", all, GpuFormat.RGBA8_UNORM, W, H, 1, 2);
        encoder.clearColorTexture(atlas, new Vector4f(0.25F, 0.5F, 0.75F, 1.0F));

        // 40 sprites of up to 130 pixels do not fit in the scratch at once, so it has to be emptied during the pass.
        int count = 120;
        Constructor<?> make = Arrays.stream(TextureAtlasSprite.class.getDeclaredConstructors()).filter(c -> c.getParameterCount() == 7).findFirst().orElseThrow();
        make.setAccessible(true);
        GpuTextureView[][] frames = new GpuTextureView[count][2];
        ByteBuffer blocks = MemoryUtil.memCalloc(count * 2 * 256);
        int x = 0;
        int y = 0;
        int row = 0;
        for (int i = 0; i < count; i++) {
            int side = i % 3 == 0 ? 128 : i % 3 == 1 ? 16 : 32;
            int padding = i % 2;
            for (int k = 0; k < 2; k++) {
                GpuTexture texture = device.createTexture(() -> "frame", GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM, side, side, 1, 2);
                for (int mip = 0; mip < 2; mip++) {
                    int size = side >> mip;
                    ByteBuffer pixels = MemoryUtil.memAlloc(size * size * 4);
                    for (int p = 0; p < size * size; p++) pixels.putInt(p * 4, (p + i * 7919 + k * 104729 + mip * 31) * 0x9E3779B1);
                    encoder.writeToTexture(texture, pixels, mip, 0, 0, 0, size, size);
                    MemoryUtil.memFree(pixels);
                }
                frames[i][k] = device.createTextureView(texture);
            }
            int full = side + 2 * padding;
            if (x + full > W) {
                x = 0;
                y += row;
                row = 0;
            }
            Identifier id = Identifier.withDefaultNamespace("sprite" + i);
            SpriteContents contents = new SpriteContents(id, new FrameSize(side, side), new NativeImage(side, side, false));
            TextureAtlasSprite sprite = (TextureAtlasSprite)make.newInstance(id, contents, W, H, x, y, padding);
            sprite.uploadSpriteUbo(blocks, i * 2 * 256, 1, W, H, 256);
            x = (x + full + 1) & ~1;
            row = Math.max(row, (full + 1) & ~1);
        }
        check(y + row <= H, "test atlas too small");
        GpuBuffer uniforms = device.createBuffer(() -> "uniforms", GpuBuffer.USAGE_UNIFORM, blocks);

        for (int tick = 0; tick < 3; tick++) {
            for (int mip = 0; mip < 2; mip++) {
                GpuTextureView view = device.createTextureView(atlas, mip, 1);
                try (RenderPass pass = encoder.createRenderPass(() -> "Animate minecraft:textures/atlas/blocks.png", RenderPassLayouts.COLOR_ONLY, view, Optional.empty())) {
                    for (int i = tick; i < count; i += tick + 1) {
                        // On the last tick the pass has to go back to the atlas half way, for a viewport that the scratch can't follow.
                        if (tick == 2 && i > count / 2) pass.setViewport(0, 0, W >> mip, H >> mip);
                        boolean mixed = i % 4 != 0;
                        CompiledRenderPipeline pipeline = pipelines.get(mixed ? RenderPipelines.ANIMATE_SPRITE_INTERPOLATE : RenderPipelines.ANIMATE_SPRITE_BLIT, pass.activeSubpass());
                        pass.setPipeline(pipeline);
                        if (mixed) {
                            pass.setUniform("CurrentSprite", frames[i][tick % 2], sampler);
                            pass.setUniform("NextSprite", frames[i][1 - tick % 2], sampler);
                        } else {
                            pass.setUniform("Sprite", frames[i][tick % 2], sampler);
                        }
                        pass.setUniform("SpriteAnimationInfo", uniforms.slice((i * 2 + mip) * 256L, 256L));
                        pass.draw(6, 1, (300 + tick) << 3, 0);
                    }
                }
            }
            encoder.submit();
        }
        long size = (long)W * H * 4 + (long)(W / 2) * (H / 2) * 4;
        GpuBuffer back = device.createBuffer(() -> "back", GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ, size);
        encoder.copyTextureToBuffer(atlas, back, 0L, 0);
        encoder.copyTextureToBuffer(atlas, back, (long)W * H * 4, 1);
        MetalNative.submit(backend.handle(), 1000L);
        check(MetalNative.waitIdle(backend.handle()) != 0, "GPU did not finish");
        byte[] pixels = new byte[(int)size];
        try (var mapped = back.map(true, false)) {
            mapped.data().get(0, pixels);
        }
        Files.write(Path.of(args[1]), pixels);

        Object scratch = field(field(backend, "commandEncoder"), "spriteScratch");
        boolean used = scratch != null && (long)field(scratch, "handle") != 0L;
        check(used == Boolean.parseBoolean(args[2]), "sprite scratch used: " + used);
        System.out.println("sprite scratch used: " + used);
        System.exit(0);
    }
}
