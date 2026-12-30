package io.github.imcinq.puremetal.backend;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * A small render target that animated sprites are drawn into before they are copied to their atlas.
 *
 * <p>Minecraft draws every animated sprite straight into the atlas, each from textures of its own. A driver that allows only so many
 * buffers in one GPU job (Project Malum's for the Raspberry Pi 5) splits that pass again and again, and every part loads and stores
 * the whole atlas. Here the parts only load and store this texture, and the atlas is touched by plain copies of the sprites' pixels.
 */
final class SpriteScratch {
    static final int SIZE = 512;
    /** Copy source and destination, sampled, render target (see pm_texture_create). */
    private static final int USAGE = 1 | 2 | 4 | 8;
    private static final String PIPELINES = "minecraft:pipeline/animate_sprite";

    private final MetalDevice device;
    private long handle;
    private int format = -1;
    private final Cells cells = new Cells(SIZE);

    SpriteScratch(final MetalDevice device) {
        this.device = device;
    }

    static boolean isSpritePipeline(final String name) {
        return name.startsWith(PIPELINES);
    }

    /** The scratch texture in the atlas's format, or 0 if it can't be created. */
    long texture(final int format) {
        if (this.handle == 0L || this.format != format) {
            this.close();
            this.handle = MetalNative.textureCreate(this.device.handle(), format, SIZE, SIZE, 1, 1, USAGE);
            this.format = format;
            if (this.handle != 0L) {
                this.device.label(this.handle, "Pure Metal animated sprites");
            }
        }
        return this.handle;
    }

    Cells cells() {
        return this.cells;
    }

    /** Copies every sprite drawn so far to its place in the atlas, and empties the scratch. The render pass must have ended. */
    void copyTo(final long atlas) {
        for (int i = 0; i < this.cells.count; i++) {
            int at = i * Cells.STRIDE;
            int[] r = this.cells.rects;
            MetalNative.copyTextureToTexture(this.device.handle(), this.handle, atlas, 0, r[at], r[at + 1], r[at + 2], r[at + 3], r[at + 4], r[at + 5]);
        }
        this.cells.clear();
    }

    void close() {
        if (this.handle != 0L) {
            MetalNative.release(this.handle);
            this.handle = 0L;
        }
    }

    /**
     * The atlas pixels {x, y, width, height} that a sprite's quad covers, from its SpriteAnimationInfo block (projection, then sprite
     * matrix, both column-major). Null when the quad is not a whole-pixel rectangle inside the atlas.
     */
    static int @Nullable [] rect(final long block, final int atlasWidth, final int atlasHeight) {
        float[] projection = new float[16];
        float[] sprite = new float[16];
        for (int i = 0; i < 16; i++) {
            projection[i] = MemoryUtil.memGetFloat(block + i * 4L);
            sprite[i] = MemoryUtil.memGetFloat(block + 64L + i * 4L);
        }
        return rect(projection, sprite, atlasWidth, atlasHeight);
    }

    static int @Nullable [] rect(final float[] projection, final float[] sprite, final int atlasWidth, final int atlasHeight) {
        double[] a = corner(projection, sprite, 0, 0, atlasWidth, atlasHeight);
        double[] b = corner(projection, sprite, 1, 1, atlasWidth, atlasHeight);
        double[] c = corner(projection, sprite, 1, 0, atlasWidth, atlasHeight);
        int x = (int)Math.rint(a[0]);
        int y = (int)Math.rint(a[1]);
        int right = (int)Math.rint(b[0]);
        int bottom = (int)Math.rint(b[1]);
        // The third corner rules out rotation. A flipped quad has a negative size.
        boolean whole = near(a[0], x) && near(a[1], y) && near(b[0], right) && near(b[1], bottom) && near(c[0], right) && near(c[1], y);
        if (!whole || x < 0 || y < 0 || right <= x || bottom <= y || right > atlasWidth || bottom > atlasHeight) {
            return null;
        }
        return new int[] {x, y, right - x, bottom - y};
    }

    private static boolean near(final double value, final int whole) {
        return Math.abs(value - whole) < 0.02; // false for NaN
    }

    private static double[] corner(final float[] p, final float[] s, final int x, final int y, final int width, final int height) {
        double[] v = new double[4];
        for (int row = 0; row < 4; row++) {
            v[row] = (double)s[row] * x + (double)s[4 + row] * y + s[12 + row];
        }
        double[] clip = new double[4];
        for (int row = 0; row < 4; row++) {
            clip[row] = p[row] * v[0] + p[4 + row] * v[1] + p[8 + row] * v[2] + p[12 + row] * v[3];
        }
        return new double[] {(clip[0] / clip[3] + 1.0) * 0.5 * width, (clip[1] / clip[3] + 1.0) * 0.5 * height};
    }

    /** Rows of cells in a square, filled left to right and top to bottom. */
    static final class Cells {
        static final int STRIDE = 6;
        private final int size;
        private int x;
        private int y;
        private int rowHeight;
        int count;
        /** {cell x, cell y, atlas x, atlas y, width, height} of each sprite. */
        int[] rects = new int[64 * STRIDE];

        Cells(final int size) {
            this.size = size;
        }

        boolean fits(final int width, final int height) {
            return width <= this.size && height <= this.size;
        }

        /** Takes a cell for an atlas rectangle. False when there is no room left. */
        boolean add(final int[] atlas) {
            int width = atlas[2];
            int height = atlas[3];
            int cellX = this.x;
            int cellY = this.y;
            int row = this.rowHeight;
            if (cellX + width > this.size) {
                cellX = 0;
                cellY += row;
                row = 0;
            }
            if (cellX + width > this.size || cellY + height > this.size) {
                return false;
            }
            this.x = cellX + width;
            this.y = cellY;
            this.rowHeight = Math.max(row, height);
            int at = this.count++ * STRIDE;
            if (at == this.rects.length) {
                this.rects = Arrays.copyOf(this.rects, at * 2);
            }
            this.rects[at] = cellX;
            this.rects[at + 1] = cellY;
            this.rects[at + 2] = atlas[0];
            this.rects[at + 3] = atlas[1];
            this.rects[at + 4] = width;
            this.rects[at + 5] = height;
            return true;
        }

        int lastX() {
            return this.rects[(this.count - 1) * STRIDE];
        }

        int lastY() {
            return this.rects[(this.count - 1) * STRIDE + 1];
        }

        void clear() {
            this.x = 0;
            this.y = 0;
            this.rowHeight = 0;
            this.count = 0;
        }
    }
}
