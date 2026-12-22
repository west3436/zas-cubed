/**
 * Adapters for other mods: ZAS³'s table of them ({@link io.github.west3436.zas.compat.ZasAdapters}),
 * which SS13 Framework's loader goes through, starting each adapter only when its target is
 * installed in a supported version (COMPAT-002, SPACE-003, MEK-001). The adapters themselves live in
 * projects of their own, such as {@code compat-adastra}, and nothing here names their classes or
 * their targets' but as text, as what their mixins need is ({@link
 * io.github.west3436.zas.compat.AdapterHooks}).
 */
package io.github.west3436.zas.compat;
