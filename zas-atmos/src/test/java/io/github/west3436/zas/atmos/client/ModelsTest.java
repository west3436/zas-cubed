package io.github.west3436.zas.atmos.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/** The block and item models as files: holes in them that no test in a world would show. */
class ModelsTest {
    private static final Path ASSETS =
            Path.of(System.getProperty("zas_atmos.resources")).resolve("assets").resolve("zas_atmos");
    private static final Path MODELS = ASSETS.resolve("models");
    private static final Path TEXTURES = ASSETS.resolve("textures");
    private static final String FITTING = "zas_atmos:block/pipe_fitting";

    /** How far an icon may reach past its slot, in pixels: less than one that shows. */
    private static final float OVER = 0.5f;

    private static JsonObject read(Path file) throws IOException {
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    /** The mod's models in a folder, by name, each with its parents' parts of the mod's filled in. */
    private static Map<String, JsonObject> models(String folder) throws IOException {
        List<Path> files;
        try (Stream<Path> list = Files.list(MODELS.resolve(folder))) {
            files = list.toList();
        }
        Map<String, JsonObject> models = new TreeMap<>();
        for (Path file : files) {
            models.put(file.getFileName().toString().replace(".json", ""), resolved(read(file)));
        }
        return models;
    }

    private static JsonObject resolved(JsonObject model) throws IOException {
        String parent = model.has("parent") ? model.get("parent").getAsString() : "";
        if (!parent.startsWith("zas_atmos:")) {
            return model;
        }
        JsonObject above = resolved(read(MODELS.resolve(parent.substring("zas_atmos:".length()) + ".json")));
        for (String map : List.of("textures", "display")) {
            JsonObject merged = above.has(map) ? above.getAsJsonObject(map).deepCopy() : new JsonObject();
            if (model.has(map)) {
                model.getAsJsonObject(map).entrySet().forEach(e -> merged.add(e.getKey(), e.getValue()));
            }
            above.add(map, merged);
        }
        if (model.has("elements")) {
            above.add("elements", model.get("elements"));
        }
        return above;
    }

    private static List<JsonObject> elements(JsonObject model) {
        List<JsonObject> elements = new ArrayList<>();
        if (model.has("elements")) {
            model.getAsJsonArray("elements").forEach(e -> elements.add(e.getAsJsonObject()));
        }
        return elements;
    }

    private static float at(JsonObject object, String array, int index) {
        return object.getAsJsonArray(array).get(index).getAsFloat();
    }

    /**
     * Pipe fittings are drawn from an atlas that is empty between its parts, so a face mapped off a
     * part has a hole in it. The circulator's were.
     */
    @Test
    void every_pipe_fitting_is_drawn_from_a_part_of_its_texture() throws IOException {
        BufferedImage atlas =
                ImageIO.read(TEXTURES.resolve("block/pipe_fitting.png").toFile());
        int scale = atlas.getWidth() / 16;
        List<String> holes = new ArrayList<>();
        int faces = 0;
        for (Map.Entry<String, JsonObject> model : models("block").entrySet()) {
            for (JsonObject element : elements(model.getValue())) {
                for (Map.Entry<String, JsonElement> face :
                        element.getAsJsonObject("faces").entrySet()) {
                    JsonObject f = face.getValue().getAsJsonObject();
                    String texture = f.get("texture").getAsString().substring(1);
                    JsonElement path =
                            model.getValue().getAsJsonObject("textures").get(texture);
                    if (path == null || !path.getAsString().equals(FITTING)) {
                        continue;
                    }
                    faces++;
                    float u0 = Math.min(at(f, "uv", 0), at(f, "uv", 2)) * scale;
                    float u1 = Math.max(at(f, "uv", 0), at(f, "uv", 2)) * scale;
                    float v0 = Math.min(at(f, "uv", 1), at(f, "uv", 3)) * scale;
                    float v1 = Math.max(at(f, "uv", 1), at(f, "uv", 3)) * scale;
                    boolean hole = false;
                    for (int u = (int) u0; u < u1; u++) {
                        for (int v = (int) v0; v < v1; v++) {
                            hole |= atlas.getRGB(u, v) >>> 24 != 255;
                        }
                    }
                    if (hole) {
                        holes.add(model.getKey() + " " + element.get("from") + " " + face.getKey());
                    }
                }
            }
        }
        assertTrue(faces > 100, "only " + faces + " faces use " + FITTING);
        assertEquals(List.of(), holes);
    }

    /** From above, a gauge's rim is its housing's top, just under the dial so the two don't flicker. */
    @Test
    void the_gauges_housing_has_a_top_under_its_dial() throws IOException {
        for (String gauge : List.of("gauge_pressure", "gauge_share", "gauge_temperature")) {
            float dial = 0;
            List<Float> tops = new ArrayList<>();
            for (JsonObject element : elements(read(MODELS.resolve("block/" + gauge + ".json")))) {
                JsonObject faces = element.getAsJsonObject("faces");
                boolean flat = at(element, "from", 1) == at(element, "to", 1);
                if (flat) {
                    dial = at(element, "to", 1);
                } else if (at(element, "to", 1) > 0) {
                    assertTrue(faces.has("up"), gauge + ": no top on the box from " + element.get("from"));
                    tops.add(at(element, "to", 1));
                }
            }
            assertEquals(3, tops.size(), gauge + "'s boxes");
            for (float top : tops) {
                assertTrue(top < dial && dial - top < 0.25f, gauge + ": a top at " + top + ", the dial at " + dial);
            }
        }
    }

    /** The radiator pipe's tube is closed where it ends, so its item isn't seen into. */
    @Test
    void the_radiator_pipes_tube_has_ends() throws IOException {
        for (Map.Entry<String, List<String>> pipe : Map.of(
                        "radiator_pipe_straight", List.of("north", "south"),
                        "radiator_pipe_arm", List.of("north"),
                        "radiator_adaptor", List.of("north", "south"))
                .entrySet()) {
            for (String end : pipe.getValue()) {
                float edge = end.equals("north") ? 0 : 16;
                List<JsonObject> there = elements(read(MODELS.resolve("block/" + pipe.getKey() + ".json"))).stream()
                        .filter(e -> at(e, end.equals("north") ? "from" : "to", 2) == edge)
                        .toList();
                assertFalse(there.isEmpty(), pipe.getKey() + " doesn't reach its " + end + " edge");
                for (JsonObject element : there) {
                    assertTrue(
                            element.getAsJsonObject("faces").has(end),
                            pipe.getKey() + ": the box from " + element.get("from") + " is open to the " + end);
                }
            }
        }
    }

    /** An item drawn as its block fits its slot. The air sensor's icon was up and left of it. */
    @Test
    void every_block_models_icon_is_in_its_slot() throws IOException {
        List<String> out = new ArrayList<>();
        int icons = 0;
        for (Map.Entry<String, JsonObject> model : models("item").entrySet()) {
            List<JsonObject> elements = elements(model.getValue());
            JsonObject display = model.getValue().getAsJsonObject("display");
            if (elements.isEmpty() || display == null || !display.has("gui")) {
                continue; // a flat icon, or vanilla's own view of a block
            }
            icons++;
            JsonObject gui = display.getAsJsonObject("gui");
            Matrix4f view = new Matrix4f();
            if (gui.has("translation")) {
                view.translate(vector(gui.getAsJsonArray("translation")));
            }
            if (gui.has("rotation")) {
                Vector3f turn = vector(gui.getAsJsonArray("rotation")).mul((float) (Math.PI / 180));
                view.rotateXYZ(turn.x, turn.y, turn.z);
            }
            if (gui.has("scale")) {
                view.scale(vector(gui.getAsJsonArray("scale")));
            }
            view.translate(-8, -8, -8);
            Vector3f least = new Vector3f(Float.MAX_VALUE);
            Vector3f most = new Vector3f(-Float.MAX_VALUE);
            for (JsonObject element : elements) {
                for (int corner = 0; corner < 8; corner++) {
                    Vector3f at = view.transformPosition(new Vector3f(
                            at(element, (corner & 1) == 0 ? "from" : "to", 0),
                            at(element, (corner & 2) == 0 ? "from" : "to", 1),
                            at(element, (corner & 4) == 0 ? "from" : "to", 2)));
                    least.min(at);
                    most.max(at);
                }
            }
            if (Math.min(least.x, least.y) < -8 - OVER || Math.max(most.x, most.y) > 8 + OVER) {
                out.add(String.format(
                        "%s: x %.1f to %.1f, y %.1f to %.1f", model.getKey(), least.x, most.x, least.y, most.y));
            }
        }
        assertTrue(icons > 5, "only " + icons + " icons are block models");
        assertEquals(List.of(), out);
    }

    private static Vector3f vector(JsonArray xyz) {
        return new Vector3f(
                xyz.get(0).getAsFloat(), xyz.get(1).getAsFloat(), xyz.get(2).getAsFloat());
    }
}
