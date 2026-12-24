/**
 * What datapacks say the device windows look like: textures and text colours drawn in place of the
 * TGUI look that SS13 Framework draws in code.
 *
 * <ul>
 *   <li>{@link io.github.west3436.zas.atmos.window.WindowSkin}: the datapack format;
 *   <li>{@link io.github.west3436.zas.atmos.window.WindowSkins}: the server's skins, and each
 *       client's copy of them.
 * </ul>
 *
 * <p>A datapack names the textures; the images are in a resource pack, as the game never sends a
 * datapack's files to clients. The client draws them in {@link
 * io.github.west3436.zas.atmos.client.SkinnedWindows}.
 */
package io.github.west3436.zas.atmos.window;
