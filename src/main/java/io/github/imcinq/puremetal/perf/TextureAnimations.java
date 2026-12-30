package io.github.imcinq.puremetal.perf;

import io.github.imcinq.puremetal.scale.ScaleConfig;
import java.util.Properties;

/**
 * Texture Animations: while off, animated textures (water, lava, fire, portals and animated items) hold the frame they are on, and nothing
 * is drawn into the texture atlases each tick. An atlas draws every texture's first frame when it loads, so none is ever blank. On by
 * default; toggled in Pure Metal's settings (stored as textureAnimations in config/puremetal.properties), or forced at startup with
 * -Dpuremetal.textureAnimations=true|false.
 */
public final class TextureAnimations {
    private static volatile boolean enabled = readEnabled();

    private TextureAnimations() {
    }

    private static boolean readEnabled() {
        String property = System.getProperty("puremetal.textureAnimations");
        if (property == null) {
            Properties p = ScaleConfig.readProperties();
            property = p == null ? null : p.getProperty("textureAnimations");
        }
        // Only an explicit "false" turns them off, so a damaged value keeps the default.
        return property == null || !property.trim().equalsIgnoreCase("false");
    }

    public static boolean enabled() {
        return enabled;
    }

    public static void setEnabled(final boolean value) {
        if (ScaleConfig.benchLocked() || value == enabled) {
            return;
        }
        enabled = value;
        ScaleConfig.writeProperties(p -> p.setProperty("textureAnimations", Boolean.toString(value)));
    }
}
