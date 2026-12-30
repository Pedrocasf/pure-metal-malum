// Headless Fabric check of the Texture Animations setting, on Minecraft's own TextureAtlas with the mixin applied. Calls Knot.init, never
// Minecraft.main. Arguments: an empty game directory. test_texture_animations.py runs it.
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.Iterator;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.launch.knot.Knot;

public final class TestTextureAnimations {
    static void check(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }

    public static void main(final String[] args) throws Exception {
        Path saved = Path.of(args[0], "config/puremetal.properties");
        boolean savedOff = Files.exists(saved);
        ClassLoader loader = new Knot(EnvType.CLIENT).init(new String[] {"--gameDir", args[0]});
        Class<?> setting = Class.forName("io.github.imcinq.puremetal.perf.TextureAnimations", true, loader);
        Method enabled = setting.getMethod("enabled");
        Method setEnabled = setting.getMethod("setEnabled", boolean.class);
        check((boolean)enabled.invoke(null) != savedOff, "default or saved value not respected");

        Class<?> type = Class.forName("net.minecraft.client.renderer.texture.TextureAtlas", false, loader);
        Field unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        sun.misc.Unsafe unsafe = (sun.misc.Unsafe)unsafeField.get(null);
        Object atlas = unsafe.allocateInstance(type);
        Field texture = type.getDeclaredField("texture");
        texture.setAccessible(true);
        texture.set(atlas, unsafe.allocateInstance(texture.getType()));
        int[] steps = {0};
        Field states = type.getDeclaredField("animatedTexturesStates");
        states.setAccessible(true);
        states.set(atlas, new AbstractList<Object>() {
            @Override
            public Object get(final int index) {
                throw new IndexOutOfBoundsException(index);
            }

            @Override
            public int size() {
                return 0;
            }

            @Override
            public Iterator<Object> iterator() {
                steps[0]++;
                return super.iterator();
            }
        });
        Method cycle = type.getMethod("cycleAnimationFrames");
        for (boolean on : new boolean[] {false, true, false, true}) {
            setEnabled.invoke(null, on);
            steps[0] = 0;
            cycle.invoke(atlas);
            check((steps[0] > 0) == on, "animations " + (on ? "did not run while on" : "ran while off"));
            check((boolean)enabled.invoke(null) == on, "value not applied");
            String text = Files.exists(saved) ? Files.readString(saved) : "";
            check(text.contains("textureAnimations=" + on), "value not saved: " + text);
            check(!savedOff || text.contains("renderScale=75"), "another saved setting was lost");
        }
        System.out.println("PASS Texture Animations " + (savedOff ? "(saved off)" : "(default on)"));
    }
}
