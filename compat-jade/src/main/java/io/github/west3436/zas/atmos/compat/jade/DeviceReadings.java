package io.github.west3436.zas.atmos.compat.jade;

import io.github.west3436.ss13.compat.jade.Lead;
import io.github.west3436.ss13.compat.jade.Leads;
import io.github.west3436.ss13.compat.jade.Output;
import io.github.west3436.ss13.compat.jade.Reading;
import io.github.west3436.ss13.compat.jade.Row;
import io.github.west3436.ss13.compat.jade.Rows;
import io.github.west3436.zas.api.gas.GasMixture;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.gas.StandardAir;
import io.github.west3436.zas.atmos.airlock.AirSensorBlockEntity;
import io.github.west3436.zas.atmos.airlock.AirlockControllerBlockEntity;
import io.github.west3436.zas.atmos.analyzer.AnalyzerTarget;
import io.github.west3436.zas.atmos.controller.AreaAirControllerBlockEntity;
import io.github.west3436.zas.atmos.electrolyzer.ElectrolyzerBlockEntity;
import io.github.west3436.zas.atmos.gas.GasStore;
import io.github.west3436.zas.atmos.gauge.GaugeBlock;
import io.github.west3436.zas.atmos.gauge.GaugeBlockEntity;
import io.github.west3436.zas.atmos.gear.GasTankItem;
import io.github.west3436.zas.atmos.heater.ThermoMachineBlockEntity;
import io.github.west3436.zas.atmos.holder.TankHolderBlockEntity;
import io.github.west3436.zas.atmos.inline.InlineDeviceEntity;
import io.github.west3436.zas.atmos.inline.PortedBlock;
import io.github.west3436.zas.atmos.miner.GasMinerBlockEntity;
import io.github.west3436.zas.atmos.pipe.PipeNodeEntity;
import io.github.west3436.zas.atmos.pipe.PipePort;
import io.github.west3436.zas.atmos.portable.PortableGasDevice;
import io.github.west3436.zas.atmos.teg.TegBlockEntity;
import io.github.west3436.zas.atmos.teg.TegStatus;
import io.github.west3436.zas.atmos.ttv.TransferValve;
import io.github.west3436.zas.atmos.ttv.TransferValveBlockEntity;
import io.github.west3436.zas.atmos.ttv.TransferValveItem;
import io.github.west3436.zas.atmos.turbine.TurbineBlockEntity;
import io.github.west3436.zas.atmos.turbine.TurbineControllerBlockEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * What each of the content mod's devices reads when a player looks at it (COMPAT-030, COMPAT-031).
 * The values are the device's own, taken from its block entity: its devices offer no gas
 * capability, one with several ports holds several bodies of gas that one capability couldn't tell
 * apart, and a controller or a sensor holds no gas at all.
 *
 * <ul>
 *   <li><b>One body of gas</b> (a pipe and every device that is one node of a pipe network, a
 *       canister, a large gas tank from either half, a portable pump or scrubber): its pressure,
 *       temperature and gases. A node reads as its network does, since it holds its share of the
 *       network's gas by volume.
 *   <li><b>A gauge</b>: what it reads, as one body of gas: the vessel or network it is on, or the
 *       port of a pump, filter or mixer it is by. Its needle shows one value of it; this shows each.
 *   <li><b>Several ports</b> (a pump, filter, mixer or electrolyzer): each port's pressure and
 *       temperature, and no gases.
 *   <li><b>Tanks</b>: a tank holder reads the tank a click takes out, the last one put in; a tank
 *       transfer valve reads each tank it holds, and the gases if it holds one.
 *   <li><b>A room's reading</b> (an area air controller that has power, an air sensor, an airlock
 *       controller, a heater or air conditioner that is on): the pressure or temperature the device
 *       last read, as its own window shows, and never the room's gases. Those are the analyzer's
 *       (COMPAT-032).
 *   <li><b>A gas miner</b> that is on: the pressure of the room it fills, and the gas it makes.
 *   <li><b>A TEG core</b> that is on: its hot and its cold stream as they come in, and its power.
 *   <li><b>A gas turbine</b>: its chamber, its exhaust's pressure, its speed and its power. <b>Its
 *       controller</b> reads the same of the turbine it links, without the exhaust.
 *   <li><b>Anything else</b> reads nothing: a central controller, fire alarm, igniter, firelock,
 *       airlock, recharger or generator.
 * </ul>
 *
 * <p>Reading changes nothing: no network is built and nothing is marked changed. Server thread.
 */
final class DeviceReadings {
    private static final Lead[] PORTS = {Leads.IN, Leads.OUT, Leads.SIDE};

    private DeviceReadings() {}

    /**
     * Whether a block entity is of a kind that can have a reading. The client asks the server only
     * about these, so it uses nothing but the block entity's class.
     */
    static boolean reads(@Nullable BlockEntity be) {
        return be instanceof PipeNodeEntity
                || be instanceof GaugeBlockEntity
                || be instanceof InlineDeviceEntity
                || be instanceof PortableGasDevice
                || be instanceof TankHolderBlockEntity
                || be instanceof TransferValveBlockEntity
                || be instanceof AreaAirControllerBlockEntity
                || be instanceof AirSensorBlockEntity
                || be instanceof AirlockControllerBlockEntity
                || be instanceof ThermoMachineBlockEntity
                || be instanceof GasMinerBlockEntity
                || be instanceof TegBlockEntity
                || be instanceof TurbineBlockEntity
                || be instanceof TurbineControllerBlockEntity;
    }

    /**
     * What a block entity reads now.
     *
     * @return its reading, or null if it has none: it isn't one of the kinds above, or it has read
     *     nothing yet
     */
    static @Nullable Reading of(@Nullable BlockEntity be) {
        if (be == null || be.isRemoved()) {
            return null;
        }
        if (be instanceof PipeNodeEntity node) {
            GasParcel gas = node.share();
            return body(Leads.BODY, "", gas.moles(), gas.temperature(), node.nodeVolume());
        }
        if (be instanceof InlineDeviceEntity device) {
            return ports(device);
        }
        if (be instanceof GaugeBlockEntity gauge) {
            return gauge(gauge);
        }
        if (be instanceof PortableGasDevice portable) {
            GasStore store = portable.store();
            return body(Leads.BODY, "", store.moles(), store.temperature(), store.volume());
        }
        if (be instanceof TankHolderBlockEntity holder) {
            int count = holder.count();
            return count == 0 ? null : tanks(List.of(holder.tanks().getStackInSlot(count - 1)));
        }
        if (be instanceof TransferValveBlockEntity valve) {
            ItemStack item = valve.item();
            List<ItemStack> held = new ArrayList<>(2);
            for (int place : new int[] {TransferValve.FIRST, TransferValve.SECOND}) {
                ItemStack tank = TransferValveItem.tank(item, place);
                if (!tank.isEmpty()) {
                    held.add(tank);
                }
            }
            return tanks(held);
        }
        if (be instanceof AreaAirControllerBlockEntity controller) {
            double[] values = controller.values();
            // Pressure and temperature come first among its readings.
            return controller.powered() && values.length >= 2 ? room(values[0], values[1]) : null;
        }
        if (be instanceof AirSensorBlockEntity sensor) {
            return room(sensor.pressure(), Double.NaN);
        }
        if (be instanceof AirlockControllerBlockEntity airlock) {
            return room(airlock.chamberKpa(), Double.NaN);
        }
        if (be instanceof ThermoMachineBlockEntity machine) {
            return room(Double.NaN, machine.roomTemperature());
        }
        if (be instanceof GasMinerBlockEntity miner) {
            return miner.isOn() ? miner(miner) : null;
        }
        if (be instanceof TegBlockEntity teg) {
            return teg.status() == TegStatus.OFF ? null : generator(teg);
        }
        if (be instanceof TurbineBlockEntity turbine) {
            return turbine(turbine, true);
        }
        if (be instanceof TurbineControllerBlockEntity controller) {
            TurbineBlockEntity turbine = controller.turbine();
            return turbine == null ? null : turbine(turbine, false);
        }
        return null;
    }

    /** The room a miner fills, once it has read it, and its gas. */
    private static Reading miner(GasMinerBlockEntity miner) {
        List<Row> rows = Double.isNaN(miner.roomPressure())
                ? List.of()
                : List.of(new Row(Leads.BODY, (float) miner.roomPressure(), Float.NaN));
        return reading(rows, new GasMade(miner.gas().toString()));
    }

    /** A core's two streams as they come in, the hot one first, without one that has no gas; and its power. */
    private static Reading generator(TegBlockEntity teg) {
        List<Row> rows = new ArrayList<>(2);
        for (int side = 0; side < 2; side++) {
            double kelvin = teg.temperature(side, true);
            if (kelvin > 0) {
                Lead lead = side == 0 ? GasLead.HOT : GasLead.COLD;
                rows.add(new Row(lead, (float) teg.pressure(side, true), (float) kelvin));
            }
        }
        return reading(rows, new Output(Float.NaN, (float) teg.powerPerTick()));
    }

    /**
     * A turbine's chamber, while it is a sealed room, and its speed and power.
     *
     * @param exhaust whether to read its exhaust's pressure too
     * @return null if it has no chamber and is still
     */
    private static @Nullable Reading turbine(TurbineBlockEntity turbine, boolean exhaust) {
        List<Row> rows = new ArrayList<>(2);
        if (turbine.chamberTemperature() > 0) {
            rows.add(new Row(exhaust ? Leads.IN : Leads.BODY, (float) turbine.chamberPressure(), (float)
                    turbine.chamberTemperature()));
            if (exhaust) {
                rows.add(new Row(Leads.OUT, (float) turbine.exhaustPressure(), Float.NaN));
            }
        } else if (turbine.rpm() <= 0) {
            return null;
        }
        return reading(rows, new Output((float) turbine.rpm(), (float) turbine.powerPerTick()));
    }

    /** What a gauge reads, as one body of gas; null if what it is on has gone. */
    private static @Nullable Reading gauge(GaugeBlockEntity gauge) {
        AnalyzerTarget target = GaugeBlock.reads(gauge.getLevel(), gauge.getBlockPos(), gauge.getBlockState());
        if (target == null) {
            return null;
        }
        BlockEntity host = gauge.getLevel().getBlockEntity(target.pos());
        if (target.port() >= 0 && host instanceof InlineDeviceEntity device) {
            PipePort port = device.port(target.port());
            GasParcel gas = port.share();
            return body(Leads.BODY, "", gas.moles(), gas.temperature(), port.nodeVolume());
        }
        return host instanceof PipeNodeEntity ? of(host) : null;
    }

    /** A row for each of a device's ports, in the ports' order. */
    private static @Nullable Reading ports(InlineDeviceEntity device) {
        if (!(device.getBlockState().getBlock() instanceof PortedBlock block)) {
            return null;
        }
        int count = Math.min(block.portFaces(device.getBlockState()).size(), PORTS.length);
        List<Row> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            PipePort port = device.port(i);
            GasParcel gas = port.share();
            if (device instanceof ElectrolyzerBlockEntity) {
                // Both of its ports are outlets, so each shows the gas it gives.
                String given = (i == ElectrolyzerBlockEntity.OXYGEN ? StandardAir.OXYGEN : ElectrolyzerBlockEntity.H2)
                        .toString();
                rows.add(row(GasLead.GAS, given, gas.moles(), gas.temperature(), port.nodeVolume()));
            } else {
                rows.add(row(PORTS[i], "", gas.moles(), gas.temperature(), port.nodeVolume()));
            }
        }
        return reading(rows);
    }

    /** A row for each tank, and the gases if there is one tank. */
    private static @Nullable Reading tanks(List<ItemStack> tanks) {
        List<Row> rows = new ArrayList<>(tanks.size());
        GasParcel last = GasParcel.EMPTY;
        for (ItemStack tank : tanks) {
            if (!(tank.getItem() instanceof GasTankItem kind)) {
                continue;
            }
            last = GasTankItem.gas(tank);
            String item = BuiltInRegistries.ITEM.getKey(kind).toString();
            rows.add(row(Leads.ITEM, item, last.moles(), last.temperature(), kind.volume()));
        }
        if (rows.isEmpty()) {
            return null;
        }
        return rows.size() == 1 ? holding(rows.get(0), last.moles()) : reading(rows);
    }

    /** One body of gas: its row, and its gases. */
    private static Reading body(
            Lead lead, String id, Map<ResourceLocation, Double> moles, double temperature, double volume) {
        return holding(row(lead, id, moles, temperature, volume), moles);
    }

    /** A body's row, then its gases, unless it is a vacuum. */
    private static Reading holding(Row row, Map<ResourceLocation, Double> moles) {
        List<Gases.Share> shares = Shares.of(moles);
        return shares.isEmpty() ? Reading.of(row) : Reading.of(Rows.of(row), new Gases(shares));
    }

    /** The rows, if there are any, then the other parts. */
    private static Reading reading(List<Row> rows, Reading.Part... others) {
        List<Reading.Part> parts = new ArrayList<>(1 + others.length);
        if (!rows.isEmpty()) {
            parts.add(new Rows(rows));
        }
        parts.addAll(List.of(others));
        return new Reading(parts);
    }

    /** What a device last read of its room; null if it read neither value. */
    private static @Nullable Reading room(double kpa, double kelvin) {
        if (Double.isNaN(kpa) && Double.isNaN(kelvin)) {
            return null;
        }
        return Reading.of(new Row(Leads.BODY, (float) kpa, (float) kelvin));
    }

    /** A body of gas in its volume, at nRT/V. A vacuum has a pressure, 0, and no temperature. */
    private static Row row(
            Lead lead, String id, Map<ResourceLocation, Double> moles, double temperature, double volume) {
        double total = 0;
        for (double amount : moles.values()) {
            total += amount;
        }
        if (!(total > 0)) {
            return new Row(lead, id, 0, Float.NaN);
        }
        float kpa = (float) (total * GasMixture.GAS_CONSTANT * temperature / volume);
        return new Row(lead, id, kpa, (float) temperature);
    }
}
