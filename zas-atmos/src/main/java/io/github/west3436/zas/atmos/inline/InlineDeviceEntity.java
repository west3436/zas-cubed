package io.github.west3436.zas.atmos.inline;

import io.github.west3436.ss13.api.label.Labelled;
import io.github.west3436.ss13.api.label.Labels;
import io.github.west3436.ss13.api.power.DevicePower;
import io.github.west3436.ss13.api.power.PowerChannel;
import io.github.west3436.ss13.api.power.PowerPriority;
import io.github.west3436.ss13.device.LoadedBlocks;
import io.github.west3436.ss13.device.RedstoneControl;
import io.github.west3436.ss13.device.RedstoneControlled;
import io.github.west3436.zas.api.gas.GasParcel;
import io.github.west3436.zas.api.mutation.GasMutations;
import io.github.west3436.zas.atmos.device.AtmosDevice;
import io.github.west3436.zas.atmos.gas.GasFate;
import io.github.west3436.zas.atmos.pipe.GasHandlers;
import io.github.west3436.zas.atmos.pipe.PipeHost;
import io.github.west3436.zas.atmos.pipe.PipeNode;
import io.github.west3436.zas.atmos.pipe.PipeNodeEntity;
import io.github.west3436.zas.atmos.pipe.PipePort;
import io.github.west3436.zas.atmos.pipe.PipeVolumes;
import io.github.west3436.zas.atmos.power.PoweredPart;
import io.github.west3436.zas.atmos.power.StepPayment;
import io.github.west3436.zas.atmos.registry.AtmosSounds;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * The block entity of a {@link PortedBlock}: a pump, filter or mixer (architecture §11.5), or the
 * electrolyzer. It has one 200 L {@link PipePort} per port face (CONT-007), each in a network of its
 * own, and moves gas between them, or into them, in {@link #work}, only while it is switched on and
 * powered.
 *
 * <p>It is an area air controller's part, powered through its zone or a multitool link like a vent:
 * in the gas-handling group (CONT-064) unless it says otherwise. It draws {@link #drawWhenOn()} FE/t
 * while it is on (CONT-065) and works only in the steps that were paid for ({@link StepPayment}).
 *
 * <p>A device extends this, gives {@link #work} and {@link #drawWhenOn}, and opens a menu that
 * extends {@link InlineDeviceMenu}.
 */
public abstract class InlineDeviceEntity extends AtmosDevice
        implements PipeHost, PoweredPart, MenuProvider, Labelled, RedstoneControlled {
    private static final String PORTS = "Ports";
    private static final String ON = "On";

    private final PipePort[] ports;
    private final DevicePower power;
    private final StepPayment payment;
    private final RedstoneControl redstone = new RedstoneControl(this);
    private boolean on;
    private boolean unloading;
    private InlineStatus status = InlineStatus.OFF;

    private final ContainerData data = new ContainerData() {
        @Override
        public int get(int index) {
            return dataValue(index);
        }

        @Override
        public void set(int index, int value) {}

        @Override
        public int getCount() {
            return dataCount();
        }
    };

    /**
     * @param type the block entity type
     * @param pos its position
     * @param state its block state
     * @param portCount its ports, as many as its block's {@link PortedBlock#portFaces}
     */
    protected InlineDeviceEntity(BlockEntityType<?> type, BlockPos pos, BlockState state, int portCount) {
        this(type, pos, state, portCount, PowerChannel.ENVIRONMENT, PowerPriority.NORMAL);
    }

    /**
     * @param type the block entity type
     * @param pos its position
     * @param state its block state
     * @param portCount its ports, as many as its block's {@link PortedBlock#portFaces}
     * @param channel the power channel it draws on (CONT-064)
     * @param priority its priority in that channel when its controller runs short (CONT-064)
     */
    protected InlineDeviceEntity(
            BlockEntityType<?> type,
            BlockPos pos,
            BlockState state,
            int portCount,
            PowerChannel channel,
            PowerPriority priority) {
        super(type, pos, state);
        power = new DevicePower(channel, priority, this::currentDraw, this::now);
        payment = new StepPayment(power);
        ports = new PipePort[portCount];
        for (int i = 0; i < portCount; i++) {
            int index = i;
            ports[i] = new PipePort(PipeVolumes.PORT, () -> links(index), this::savedIn);
        }
    }

    /** One atmos tick of moving gas, while it is on and powered; the status says what came of it. */
    protected abstract InlineStatus work(ServerLevel level);

    /** What it draws while it is on, in FE/t (CONT-065). */
    protected abstract int drawWhenOn();

    /**
     * The sound of its switch going on or off (CONT-126), or null for a device whose switch has none.
     */
    protected abstract @Nullable Supplier<SoundEvent> switchSound(boolean on);

    /**
     * Whether its block shows it running after a step that ran with this status. The default is
     * every status: a pump shows running while it is on and powered, idle or not.
     *
     * @param status what its step did, never {@link InlineStatus#OFF}
     */
    protected boolean showsRunning(InlineStatus status) {
        return true;
    }

    /** A port, in the order of its block's {@link PortedBlock#portFaces}. */
    public PipePort port(int index) {
        return ports[index];
    }

    /** The node across a port's face, if a neighbour is connected there. */
    private List<PipeNode> links(int index) {
        // Read from its chunk, if loaded in full: a read through the level would keep the chunk loaded.
        BlockState self = level instanceof ServerLevel server ? LoadedBlocks.state(server, worldPosition) : null;
        if (self == null || !(self.getBlock() instanceof PortedBlock block)) {
            return List.of();
        }
        PipeNode n = PipeHost.across(
                level, worldPosition, self, block.portFaces(self).get(index));
        return n == null ? List.of() : List.of(n);
    }

    @Override
    public PipeNode nodeOn(Direction face) {
        BlockState self = getBlockState();
        int index = self.getBlock() instanceof PortedBlock block
                ? block.portFaces(self).indexOf(face)
                : -1;
        return index < 0 ? null : ports[index];
    }

    @Override
    public double highestPressure() {
        double most = 0;
        for (PipePort p : ports) {
            most = Math.max(most, p.network().gas().pressure());
        }
        return most;
    }

    /** Rebuilds its ports' networks, and those of the nodes on their faces. */
    @Override
    public void reconnect() {
        for (PipePort p : ports) {
            p.dissolve();
            p.dissolveLinks();
        }
    }

    /** Whether it is switched on. */
    public boolean on() {
        return on;
    }

    /**
     * Switches it on or off, with its switch's sound (CONT-126). The sound follows the switch and not
     * the power: a lease isn't saved, so a device following its power would click off and on again
     * whenever its chunk loaded. Switched off, its block and its activity level follow at once; switched
     * on, they wait for its step, which is what finds out whether it has power and gas to move. Server
     * side.
     */
    public void setOn(boolean on) {
        if (on != this.on) {
            this.on = on;
            setChanged();
            Supplier<SoundEvent> sound = switchSound(on);
            if (level != null && sound != null) {
                AtmosSounds.play(level, worldPosition, sound);
            }
            if (!on && !isRemoved() && level instanceof ServerLevel server) {
                showRunning(server, false);
                reportStopped();
                finishActivity(server);
            }
        }
    }

    /** Whether it is running: on, let run by its redstone setting (CONT-170), with power to run on. */
    public boolean running() {
        return on && redstone.allows() && payment.powered();
    }

    /**
     * Whether this step's work is paid for; asked once each step. A device that needs no power
     * overrides it, as it does {@link #running()}.
     */
    protected boolean paidStep() {
        return payment.spend();
    }

    @Override
    public RedstoneControl redstone() {
        return redstone;
    }

    /** What it draws now: nothing while it is off or redstone holds it (CONT-172). */
    private int currentDraw() {
        return on && redstone.allows() ? drawWhenOn() : 0;
    }

    /** What it did at its last atmos tick: off, moving gas, or idle and why. */
    public InlineStatus status() {
        return status;
    }

    @Override
    public DevicePower power() {
        return power;
    }

    /** Its own cell: it isn't a full block, so it stands in its room. */
    @Override
    public Vec3 airPoint() {
        return Vec3.atCenterOf(worldPosition);
    }

    /**
     * Each port's turn in its network's atmos tick (CONT-100, CONT-108), whether the device is on or
     * off. This also rebuilds dissolved networks, so their gas is shared over their new members. Then
     * each port's turn with a gas handler on its face (API-025, API-026), on or off too, as a port's
     * network shares its gas with a pipe whether the device runs or not.
     */
    @Override
    protected final void beforeAtmosTick(ServerLevel level) {
        for (PipePort p : ports) {
            p.beforeAtmosTick(level);
        }
        for (int i = 0; i < ports.length && !isRemoved(); i++) {
            exchangeWithHandler(level, i);
        }
    }

    private void exchangeWithHandler(ServerLevel level, int index) {
        BlockState self = getBlockState();
        if (self.getBlock() instanceof PortedBlock block) {
            Direction face = block.portFaces(self).get(index);
            if (GasHandlers.connects(level, worldPosition, self, face)) {
                PipePort port = ports[index];
                GasHandlers.exchange(
                        level,
                        worldPosition,
                        self,
                        face,
                        new GasHandlers.Buffer(
                                () -> port.network().gas(), gas -> deliver(level, port, gas), this::isRemoved));
            }
        }
    }

    /** Puts a gas handler's gas into a port's network, or releases it if a handler's call removed the device. */
    private void deliver(ServerLevel level, PipePort port, GasParcel gas) {
        if (gas.isEmpty()) {
            return;
        }
        if (isRemoved()) {
            GasMutations.add(level, Vec3.atCenterOf(worldPosition), gas, PipeNodeEntity.RELEASE);
        } else {
            port.network().gas().add(gas);
        }
    }

    @Override
    protected final void atmosTick(ServerLevel level) {
        redstone.read();
        boolean running = running();
        boolean paid = paidStep();
        if (!running) {
            status = InlineStatus.OFF;
        } else if (paid) { // or it stays as it was, moving nothing
            status = work(level);
        }
        if (!isRemoved()) {
            showRunning(level, running && showsRunning(status));
        }
        if (!running) {
            reportStopped();
        }
    }

    private void showRunning(ServerLevel level, boolean running) {
        BlockState state = getBlockState();
        if (state.hasProperty(InlineDeviceBlock.ON) && state.getValue(InlineDeviceBlock.ON) != running) {
            level.setBlock(worldPosition, state.setValue(InlineDeviceBlock.ON, running), Block.UPDATE_CLIENTS);
        }
    }

    // ---- The menu's data ------------------------------------------------------------------------

    /** The data slots a menu syncs from this device: {@link #dataValue} by index. */
    public ContainerData data() {
        return data;
    }

    /** How many data slots it has; a device with values of its own adds them. */
    protected int dataCount() {
        return InlineDeviceMenu.DATA_COUNT;
    }

    /** A data slot's value. Menu data syncs as shorts. A device with values of its own adds them. */
    protected int dataValue(int index) {
        return switch (index) {
            case InlineDeviceMenu.DATA_ON -> on ? 1 : 0;
            case InlineDeviceMenu.DATA_POWERED -> power.isPowered() ? 1 : 0;
            case InlineDeviceMenu.DATA_STATUS -> status.ordinal();
            case InlineDeviceMenu.DATA_REDSTONE -> redstone.data();
            default -> {
                int port = index - InlineDeviceMenu.DATA_PRESSURE;
                yield port >= 0 && port < ports.length
                        ? (int) Math.min(Short.MAX_VALUE, Math.round(portPressure(port)))
                        : 0;
            }
        };
    }

    /** The pressure of a port's network, kPa, as its GUI shows it; 0 once the device is removed. */
    public double portPressure(int port) {
        return isRemoved() ? 0 : ports[port].network().gas().pressure();
    }

    @Override
    public Component getDisplayName() {
        return Labels.title(label(), getBlockState().getBlock().getName());
    }

    // ---- Its ports' lives, as a PipeNodeEntity's ---------------------------------------------------

    @Override
    public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel) {
            unloading = false;
            reconnect();
        }
    }

    @Override
    public void onChunkUnloaded() {
        unloading = true;
        for (PipePort p : ports) {
            p.dissolve();
        }
        super.onChunkUnloaded();
    }

    /** Removed from the world, it releases each port's share into its cell (CONT-009). */
    @Override
    public void setRemoved() {
        if (!unloading && level instanceof ServerLevel server) {
            for (PipePort p : ports) {
                GasFate.RELEASED.settle(
                        server,
                        worldPosition,
                        p.detach(),
                        p.stored()::set,
                        Vec3.atCenterOf(worldPosition),
                        PipeNodeEntity.RELEASE);
            }
        }
        super.setRemoved();
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ListTag saved = new ListTag();
        for (PipePort p : ports) {
            saved.add(p.save());
        }
        tag.put(PORTS, saved);
        tag.putBoolean(ON, on);
        power.save(tag);
        redstone.save(tag);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        ListTag saved = tag.getList(PORTS, Tag.TAG_COMPOUND);
        for (int i = 0; i < ports.length && i < saved.size(); i++) {
            ports[i].load(saved.getCompound(i));
        }
        on = tag.getBoolean(ON);
        power.load(tag);
        redstone.load(tag);
    }
}
