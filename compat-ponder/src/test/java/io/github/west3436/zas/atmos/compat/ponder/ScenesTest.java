package io.github.west3436.zas.atmos.compat.ponder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.west3436.ss13.testkit.PlayerTextScan;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.reflect.Proxy;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import net.createmod.ponder.api.registration.MultiSceneBuilder;
import net.createmod.ponder.api.registration.PonderSceneRegistrationHelper;
import net.createmod.ponder.api.scene.PonderStoryBoard;
import net.createmod.ponder.api.scene.SceneBuilder;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

/**
 * Every scene the plugin registers has what Ponder looks up only once a player opens it: its floor,
 * its title and its lines. A scene that lacks one opens on nothing, or on a bare key. Nothing here
 * starts the game: the scenes register with a stand-in for Ponder, which runs each as far as its title.
 * So a scene has to open ({@code Stage.open}) before it reads any block.
 */
class ScenesTest {
    /** The language file the scenes' text is in. */
    private static final String LANG = "assets/zas_ponder/lang/en_us.json";

    /** A scene as the plugin registers it. */
    private record Scene(List<ResourceLocation> items, ResourceLocation floor, String id) {}

    /** Thrown by the stand-in scene once it has its title, as the rest of a scene needs the game. */
    private static final class Titled extends RuntimeException {
        private static final long serialVersionUID = 1;

        private final String id;

        private Titled(String id) {
            super(id, null, false, false);
            this.id = id;
        }
    }

    private static final List<Scene> SCENES = scenes();

    /** Runs a stand-in for one of Ponder's interfaces. */
    private interface Call {
        Object with(Object self, String method, Object[] args);
    }

    private static <T> T standIn(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(
                type.getClassLoader(),
                new Class<?>[] {type},
                (self, method, args) -> call.with(self, method.getName(), args)));
    }

    @SuppressWarnings("unchecked")
    private static List<Scene> scenes() {
        List<Scene> scenes = new ArrayList<>();
        new ZasPonderPlugin().registerScenes(standIn(PonderSceneRegistrationHelper.class, (helper, method, args) -> {
            assertEquals("forComponents", method, "how a scene is registered");
            List<ResourceLocation> items = List.of((ResourceLocation[]) args[0]);
            return standIn(MultiSceneBuilder.class, (builder, add, scene) -> {
                assertEquals("addStoryBoard", add, "how a scene is registered");
                scenes.add(new Scene(items, (ResourceLocation) scene[0], id((PonderStoryBoard) scene[1])));
                return builder;
            });
        }));
        return scenes;
    }

    /** The id a scene opens with. */
    private static String id(PonderStoryBoard storyboard) {
        SceneBuilder scene = standIn(SceneBuilder.class, (self, method, args) -> {
            if (method.equals("title")) {
                throw new Titled((String) args[0]);
            }
            return null; // a scene may size its view first
        });
        try {
            storyboard.program(scene, null);
        } catch (Titled opened) {
            return opened.id;
        }
        throw new AssertionError("a scene without a title");
    }

    private static Set<String> text() throws IOException {
        try (Reader file = new InputStreamReader(
                Objects.requireNonNull(ScenesTest.class.getClassLoader().getResourceAsStream(LANG), LANG),
                StandardCharsets.UTF_8)) {
            JsonObject json = JsonParser.parseReader(file).getAsJsonObject();
            return new TreeSet<>(json.keySet());
        }
    }

    @Test
    void every_scene_has_its_floor() {
        for (Scene scene : SCENES) {
            String floor = "assets/" + scene.floor().getNamespace() + "/ponder/"
                    + scene.floor().getPath() + ".nbt";
            assertNotNull(
                    ScenesTest.class.getClassLoader().getResource(floor),
                    "the scene " + scene.id() + " has no " + floor);
        }
    }

    @Test
    void every_scene_has_a_title_of_its_own() throws IOException {
        Set<String> text = text();
        Set<String> ids = new HashSet<>();
        for (Scene scene : SCENES) {
            assertTrue(ids.add(scene.id()), "two scenes are named " + scene.id());
            String title = ZasPonderScenes.NAMESPACE + ".ponder." + scene.id() + ".header";
            assertTrue(text.contains(title), LANG + " has no " + title);
        }
    }

    /** The scenes' classes name every line in full, so each is found in them, and so is a line nothing says. */
    @Test
    void every_line_has_its_text_and_every_text_its_line() throws IOException, URISyntaxException {
        Path classes = Path.of(ZasPonderPlugin.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        Set<String> said = PlayerTextScan.of(classes, Set.of(), ZasPonderScenes.NAMESPACE).keys().stream()
                .map(PlayerTextScan.Found::text)
                .collect(Collectors.toCollection(TreeSet::new));
        assertFalse(said.isEmpty(), "found no text in " + classes);
        assertEquals(said, text(), "what the scenes say, and " + LANG);
    }

    /** Ponder's index lists the items with a scene, and no others. */
    @Test
    void the_index_lists_every_item_with_a_scene() {
        Set<ResourceLocation> listed = ZasPonderPlugin.items().stream().collect(Collectors.toCollection(TreeSet::new));
        assertEquals(ZasPonderPlugin.items().size(), listed.size(), "an item is listed twice");
        Set<ResourceLocation> shown =
                SCENES.stream().flatMap(scene -> scene.items().stream()).collect(Collectors.toCollection(TreeSet::new));
        assertEquals(shown, listed, "the items with a scene, and the ones the index lists");
    }
}
