package io.github.west3436.zas.compat.pneumaticcraft;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;

/**
 * Which PneumaticCraft: Repressurized the adapter supports (COMPAT-002): 8.0.3, its first build for
 * Minecraft 1.21.1, and every one after it. The adapter's one hook goes into PneumaticCraft's own
 * code, which may change in any build; the adapter's GameTests run with the oldest and the newest.
 *
 * <p>This class names nothing of the game's or of PneumaticCraft's, so the mixin plugin can use it
 * before the game's classes load.
 */
public final class PneumaticCraftVersions {
    /** PneumaticCraft's mod id. */
    public static final String MOD_ID = "pneumaticcraft";

    /**
     * The versions the adapter supports, written as {@code neoforge.mods.toml} writes a range. It
     * is the range of the adapter's row in {@code zas}'s adapter table.
     */
    public static final String SUPPORTED = "[8.0.3,)";

    private PneumaticCraftVersions() {}

    /**
     * Whether the adapter supports a PneumaticCraft version. Versions compare by Maven's rules, as
     * they do in {@code neoforge.mods.toml}.
     *
     * @param version the version from PneumaticCraft's mod metadata, such as {@code 8.2.24}
     * @return true if it is in {@link #SUPPORTED}
     */
    public static boolean supports(String version) {
        try {
            return VersionRange.createFromVersionSpec(SUPPORTED).containsVersion(new DefaultArtifactVersion(version));
        } catch (InvalidVersionSpecificationException e) {
            throw new IllegalStateException("Not a version range: " + SUPPORTED, e);
        }
    }
}
