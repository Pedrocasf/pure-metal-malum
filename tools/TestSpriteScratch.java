package io.github.imcinq.puremetal.backend;

import com.mojang.blaze3d.platform.NativeImage;
import java.lang.reflect.Constructor;
import java.nio.ByteBuffer;
import java.util.Arrays;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryUtil;

/** SpriteScratch reads a sprite's place from the uniform block Minecraft itself writes, and its cells never overlap. */
public final class TestSpriteScratch {
    static void check(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(final String[] args) throws Exception {
        Constructor<?> make = Arrays.stream(TextureAtlasSprite.class.getDeclaredConstructors()).filter(c -> c.getParameterCount() == 7).findFirst().orElseThrow();
        make.setAccessible(true);
        Identifier id = Identifier.withDefaultNamespace("test");
        ByteBuffer block = MemoryUtil.memCalloc(1024);
        for (int[] atlas : new int[][] {{4096, 2048}, {1024, 1024}, {128, 64}}) {
            for (int side : new int[] {8, 16, 32}) {
                for (int padding : new int[] {0, 1, 4}) {
                    for (int[] at : new int[][] {{0, 0}, {16, 8}, {atlas[0] - side - 2 * padding, atlas[1] - side - 2 * padding}}) {
                        SpriteContents contents = new SpriteContents(id, new FrameSize(side, side), new NativeImage(side, side, false));
                        TextureAtlasSprite sprite = (TextureAtlasSprite)make.newInstance(id, contents, atlas[0], atlas[1], at[0], at[1], padding);
                        MemoryUtil.memSet(block, 0);
                        sprite.uploadSpriteUbo(block, 0, 0, atlas[0], atlas[1], 256);
                        int[] rect = SpriteScratch.rect(MemoryUtil.memAddress(block), atlas[0], atlas[1]);
                        int full = side + 2 * padding;
                        check(Arrays.equals(rect, new int[] {at[0], at[1], full, full}),
                            Arrays.toString(rect) + " for " + side + "+" + padding + " at " + Arrays.toString(at) + " in " + Arrays.toString(atlas));
                        contents.close();
                    }
                }
            }
        }
        float[] identity = {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        float[] outside = identity.clone();
        outside[12] = 0.5F;
        float[] nan = identity.clone();
        nan[0] = Float.NaN;
        check(SpriteScratch.rect(identity, outside, 64, 64) == null, "outside the atlas");
        check(SpriteScratch.rect(identity, nan, 64, 64) == null, "NaN");
        check(SpriteScratch.rect(identity, identity, 63, 63) == null, "not whole pixels");

        SpriteScratch.Cells cells = new SpriteScratch.Cells(64);
        boolean[] used = new boolean[64 * 64];
        java.util.Random random = new java.util.Random(7);
        int added = 0;
        while (cells.add(new int[] {added, 3, 1 + random.nextInt(9), 1 + random.nextInt(9)})) {
            int[] r = Arrays.copyOfRange(cells.rects, added * 6, added * 6 + 6);
            check(cells.lastX() == r[0] && cells.lastY() == r[1] && r[2] == added && r[3] == 3, "recorded cell");
            for (int y = r[1]; y < r[1] + r[5]; y++) for (int x = r[0]; x < r[0] + r[4]; x++) {
                check(!used[y * 64 + x], "cells overlap");
                used[y * 64 + x] = true;
            }
            added++;
        }
        check(added > 64 && cells.count == added, "grows past the first array: " + added);
        cells.clear();
        check(cells.add(new int[] {0, 0, 64, 64}) && !cells.add(new int[] {0, 0, 1, 1}) && !cells.fits(65, 1), "a full scratch refuses");
        System.out.println("PASS sprite rectangles and cells");
    }
}
