package io.github.west3436.zas.atmos.compat.ponder;

import io.github.west3436.zas.atmos.compat.ponder.scene.Stage;
import io.github.west3436.zas.atmos.compat.ponder.scenes.AirlockScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.AreaAirControllerScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.CanisterScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.CentralControllerScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.ElectrolyzerScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.FireScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.GasMinerScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.GaugeScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.HeaterScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.HolderScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.PipeScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.PortScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.PortableScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.PowerScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.PumpScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.RadiatorScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.SidePortScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.TankScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.TegScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.ToolScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.TransferValveScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.TurbineScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.ValveScenes;
import io.github.west3436.zas.atmos.compat.ponder.scenes.VentScenes;
import java.util.List;
import java.util.Set;
import net.createmod.ponder.api.registration.PonderPlugin;
import net.createmod.ponder.api.registration.PonderSceneRegistrationHelper;
import net.createmod.ponder.api.registration.PonderTagRegistrationHelper;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

/**
 * Registers the scenes, each under the item it explains, and lists them all under one ZAS³ tag in
 * Ponder's index (CLIENT-023). The tag's name and description are
 * {@code zas_atmos.ponder.tag.atmospherics} and its {@code .description} in {@code en_us.json}.
 */
final class ZasPonderPlugin implements PonderPlugin {
    private static final ResourceLocation TAG = ZasPonderScenes.id("atmospherics");

    /**
     * The tools with a scene that are SS13 Framework's items now, under its id: what they do to this
     * mod's blocks is still this mod's.
     */
    private static final Set<String> FRAMEWORK_TOOLS = Set.of("multitool", "crowbar", "wrench");

    /** Every item with a scene, in the index's order. */
    private static final List<String> ITEMS = List.of(
            "pipe",
            "pipe_cap",
            "connector_port",
            "manual_valve",
            "redstone_valve",
            "pressure_pump",
            "volume_pump",
            "filter",
            "filter_mirrored",
            "mixer",
            "mixer_mirrored",
            // Room air and fire.
            "vent",
            "scrubber",
            "passive_vent",
            "area_air_controller",
            "heater",
            "air_conditioner",
            "fire_alarm",
            "firelock",
            "igniter",
            // Portables, power, the electrolyzer, the central controller and the handheld tools.
            "canister",
            "portable_scrubber",
            "portable_pump",
            "generator",
            "recharger",
            "electrolyzer",
            "central_atmos_controller",
            "multitool",
            "crowbar",
            "fire_extinguisher",
            "tank_transfer_valve",
            "atmos_analyzer",
            "wrench",
            // Batch 5: the tank holder, radiators, heat exchangers and airlocks.
            "tank_holder",
            "radiator_pipe",
            "radiator_adaptor",
            "heat_exchanger",
            "airlock",
            "large_airlock",
            "airlock_controller",
            "air_sensor",
            // The gauge, the large tank, the power generators and the gas miner.
            "gauge",
            "large_gas_tank",
            "teg",
            "circulator",
            "turbine",
            "compressor",
            "turbine_controller",
            "gas_miner");

    @Override
    public String getModId() {
        return ZasPonderScenes.NAMESPACE;
    }

    @Override
    public void registerScenes(PonderSceneRegistrationHelper<ResourceLocation> helper) {
        helper.forComponents(atmos("pipe"), atmos("pipe_cap")).addStoryBoard(Stage.MEDIUM, PipeScenes::pipes, TAG);
        helper.forComponents(atmos("connector_port")).addStoryBoard(Stage.MEDIUM, PortScenes::connectorPort, TAG);
        helper.forComponents(atmos("manual_valve")).addStoryBoard(Stage.MEDIUM, ValveScenes::manual, TAG);
        helper.forComponents(atmos("redstone_valve")).addStoryBoard(Stage.MEDIUM, ValveScenes::redstone, TAG);
        helper.forComponents(atmos("pressure_pump")).addStoryBoard(Stage.MEDIUM, PumpScenes::pressure, TAG);
        helper.forComponents(atmos("volume_pump")).addStoryBoard(Stage.MEDIUM, PumpScenes::volume, TAG);
        // A mirrored item places the same block, with its side port on the left (D-77).
        helper.forComponents(atmos("filter"), atmos("filter_mirrored"))
                .addStoryBoard(Stage.MEDIUM, SidePortScenes::filter, TAG);
        helper.forComponents(atmos("mixer"), atmos("mixer_mirrored"))
                .addStoryBoard(Stage.MEDIUM, SidePortScenes::mixer, TAG);

        // Room air and fire.
        helper.forComponents(atmos("vent")).addStoryBoard(Stage.MEDIUM, VentScenes::vent, TAG);
        helper.forComponents(atmos("scrubber")).addStoryBoard(Stage.MEDIUM, VentScenes::scrubber, TAG);
        helper.forComponents(atmos("passive_vent")).addStoryBoard(Stage.MEDIUM, VentScenes::passive, TAG);
        helper.forComponents(atmos("area_air_controller"))
                .addStoryBoard(Stage.MEDIUM, AreaAirControllerScenes::controller, TAG);
        helper.forComponents(atmos("heater")).addStoryBoard(Stage.SMALL, HeaterScenes::heater, TAG);
        helper.forComponents(atmos("air_conditioner")).addStoryBoard(Stage.SMALL, HeaterScenes::airConditioner, TAG);
        helper.forComponents(atmos("fire_alarm")).addStoryBoard(Stage.MEDIUM, FireScenes::fireAlarm, TAG);
        helper.forComponents(atmos("firelock")).addStoryBoard(Stage.MEDIUM, FireScenes::firelock, TAG);
        helper.forComponents(atmos("igniter")).addStoryBoard(Stage.MEDIUM, FireScenes::igniter, TAG);

        // Portables, power, the electrolyzer, the central controller and the handheld tools.
        helper.forComponents(atmos("canister")).addStoryBoard(Stage.MEDIUM, CanisterScenes::canister, TAG);
        helper.forComponents(atmos("portable_scrubber")).addStoryBoard(Stage.MEDIUM, PortableScenes::scrubber, TAG);
        helper.forComponents(atmos("portable_pump")).addStoryBoard(Stage.MEDIUM, PortableScenes::pump, TAG);
        helper.forComponents(atmos("generator")).addStoryBoard(Stage.MEDIUM, PowerScenes::generator, TAG);
        helper.forComponents(atmos("recharger")).addStoryBoard(Stage.MEDIUM, PowerScenes::recharger, TAG);
        helper.forComponents(atmos("electrolyzer")).addStoryBoard(Stage.MEDIUM, ElectrolyzerScenes::electrolyzer, TAG);
        helper.forComponents(atmos("central_atmos_controller"))
                .addStoryBoard(Stage.LARGE, CentralControllerScenes::central, TAG);
        helper.forComponents(item("multitool")).addStoryBoard(Stage.LARGE, ToolScenes::multitool, TAG);
        helper.forComponents(item("crowbar")).addStoryBoard(Stage.MEDIUM, ToolScenes::crowbar, TAG);
        helper.forComponents(atmos("fire_extinguisher")).addStoryBoard(Stage.MEDIUM, ToolScenes::fireExtinguisher, TAG);
        helper.forComponents(atmos("tank_transfer_valve"))
                .addStoryBoard(Stage.SMALL, TransferValveScenes::transferValve, TAG);
        helper.forComponents(atmos("atmos_analyzer")).addStoryBoard(Stage.MEDIUM, ToolScenes::analyzer, TAG);
        helper.forComponents(item("wrench")).addStoryBoard(Stage.MEDIUM, ToolScenes::wrench, TAG);

        // Batch 5: the tank holder, radiators, heat exchangers and airlocks.
        helper.forComponents(atmos("tank_holder")).addStoryBoard(Stage.MEDIUM, HolderScenes::tankHolder, TAG);
        helper.forComponents(atmos("radiator_pipe"), atmos("radiator_adaptor"))
                .addStoryBoard(Stage.MEDIUM, RadiatorScenes::radiator, TAG);
        helper.forComponents(atmos("heat_exchanger")).addStoryBoard(Stage.MEDIUM, RadiatorScenes::exchanger, TAG);
        helper.forComponents(atmos("airlock")).addStoryBoard(Stage.MEDIUM, AirlockScenes::airlock, TAG);
        helper.forComponents(atmos("large_airlock")).addStoryBoard(Stage.MEDIUM, AirlockScenes::largeAirlock, TAG);
        helper.forComponents(atmos("airlock_controller")).addStoryBoard(Stage.LARGE, AirlockScenes::controller, TAG);
        helper.forComponents(atmos("air_sensor")).addStoryBoard(Stage.LARGE, AirlockScenes::sensor, TAG);
        // A second scene for the firelock, and one for each airlock: a firelock fitted to a door.
        helper.forComponents(atmos("firelock"), atmos("airlock"), atmos("large_airlock"))
                .addStoryBoard(Stage.MEDIUM, AirlockScenes::firelocks, TAG);

        // The gauge, the large tank, the power generators and the gas miner.
        helper.forComponents(atmos("gauge")).addStoryBoard(Stage.MEDIUM, GaugeScenes::gauge, TAG);
        helper.forComponents(atmos("large_gas_tank")).addStoryBoard(Stage.MEDIUM, TankScenes::largeTank, TAG);
        helper.forComponents(atmos("teg"), atmos("circulator")).addStoryBoard(Stage.LARGE, TegScenes::generator, TAG);
        helper.forComponents(atmos("turbine"), atmos("compressor"), atmos("turbine_controller"))
                .addStoryBoard(Stage.LARGE, TurbineScenes::turbine, TAG);
        helper.forComponents(atmos("gas_miner")).addStoryBoard(Stage.MEDIUM, GasMinerScenes::gasMiner, TAG);
    }

    /**
     * The tag's icon shows beside every scene's title, so it's the pipe, which most scenes use. A
     * canister item would show yellow, as an empty one is.
     */
    @Override
    public void registerTags(PonderTagRegistrationHelper<ResourceLocation> helper) {
        helper.registerTag("atmospherics")
                .addToIndex()
                .item(BuiltInRegistries.ITEM.get(atmos("pipe")), true, false)
                .register();
        var tag = helper.addToTag(TAG);
        items().forEach(tag::add);
    }

    /** Every item with a scene, in the index's order. */
    static List<ResourceLocation> items() {
        return ITEMS.stream().map(ZasPonderPlugin::item).toList();
    }

    private static ResourceLocation atmos(String path) {
        return ResourceLocation.fromNamespaceAndPath("zas_atmos", path);
    }

    /** An item with a scene by its path: ZAS³'s, or SS13 Framework's for the tools that moved there. */
    private static ResourceLocation item(String path) {
        return FRAMEWORK_TOOLS.contains(path)
                ? ResourceLocation.fromNamespaceAndPath("ss13_framework", path)
                : atmos(path);
    }
}
