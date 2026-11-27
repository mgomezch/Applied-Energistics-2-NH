package appeng.container.implementations;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.text.NumberFormat;

import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.IChatComponent;

import org.jspecify.annotations.Nullable;

import appeng.api.config.CraftingAllow;
import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.security.PlayerSource;
import appeng.api.storage.data.IAEStack;
import appeng.crafting.v2.CraftingJobV2;
import appeng.me.cache.PlannedCrafts;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.util.IWideReadableNumberConverter;
import appeng.util.ItemSorters;
import appeng.util.Platform;
import appeng.util.ReadableNumberConverter;
import io.netty.buffer.ByteBuf;

/// Summary status for the crafting CPU selection widget.
///
/// An entry is usually a CPU. In crafting status screens it can also be a plan still being calculated
/// ([#KIND_PLANNING]) or calculated and waiting for a free CPU ([#KIND_WAITING_FOR_CPU]), from
/// [appeng.me.cache.PlannedCrafts]. Plan entries are never offered as targets for a job.
public class CraftingCPUStatus implements Comparable<CraftingCPUStatus> {

    public static final int KIND_CPU = 0;
    public static final int KIND_PLANNING = 1;
    public static final int KIND_WAITING_FOR_CPU = 2;

    private static final IWideReadableNumberConverter NUMBER_CONVERTER = ReadableNumberConverter.INSTANCE;

    @Nullable
    private final ICraftingCPU serverCluster;

    private final String name;
    private final int serial;
    private final long storage;
    private final long usedStorage;
    private final long coprocessors;
    private final boolean isBusy;
    private final long totalItems;
    private final long remainingItems;
    private final IAEStack<?> crafting;
    private final CraftingAllow allowMode;
    private final long craftingElapsedTime;
    private final boolean isSuspended;
    private final String sourcePlayer;
    private final boolean craftingLinkStandalone;
    private final int priority;
    private final int kind;
    private final PlannedCrafts.@Nullable Entry serverPlan;
    private final long planningSteps;
    private final long planningRate;
    /// The compute policy's status line for a plan, as chat component JSON, or empty.
    private final String planningStatus;
    private final long dispatchRate;
    private final long dispatchDemand;

    public CraftingCPUStatus() {
        this.serverCluster = null;
        this.name = "ERROR";
        this.serial = 0;
        this.storage = 0;
        this.usedStorage = 0;
        this.coprocessors = 0;
        this.isBusy = false;
        this.totalItems = 0;
        this.remainingItems = 0;
        this.crafting = null;
        this.allowMode = CraftingAllow.ALLOW_ALL;
        this.craftingElapsedTime = 0;
        this.isSuspended = false;
        this.sourcePlayer = null;
        this.craftingLinkStandalone = false;
        this.priority = 0;
        this.kind = KIND_CPU;
        this.serverPlan = null;
        this.planningSteps = 0;
        this.planningRate = 0;
        this.planningStatus = "";
        this.dispatchRate = 0;
        this.dispatchDemand = 0;
    }

    public CraftingCPUStatus(ICraftingCPU cluster, int serial) {
        this.serverCluster = cluster;
        this.name = cluster.getName();
        this.serial = serial;
        this.isBusy = cluster.isBusy();
        if (isBusy) {
            crafting = cluster.getFinalMultiOutput();
            usedStorage = cluster.getUsedStorage();
            totalItems = cluster.getStartItemCount();
            remainingItems = cluster.getRemainingItemCount();
            craftingElapsedTime = cluster.getElapsedTime();
        } else {
            crafting = null;
            usedStorage = 0;
            totalItems = 0;
            remainingItems = 0;
            craftingElapsedTime = 0;
        }
        this.storage = cluster.getAvailableStorage();
        this.coprocessors = cluster.getCoProcessors();
        this.allowMode = cluster.getCraftingAllowMode();
        this.isSuspended = cluster.isSuspended();
        this.sourcePlayer = cluster.getSourcePlayer();
        this.craftingLinkStandalone = cluster.isCraftingLinkStandalone();
        this.priority = cluster.getPriority();
        this.kind = KIND_CPU;
        this.serverPlan = null;
        this.planningSteps = 0;
        this.planningRate = 0;
        this.planningStatus = "";
        if (cluster instanceof CraftingCPUCluster cpu) {
            this.dispatchRate = cpu.getDispatchRate();
            this.dispatchDemand = cpu.getDispatchDemand();
        } else {
            this.dispatchRate = 0;
            this.dispatchDemand = 0;
        }
    }

    public CraftingCPUStatus(PlannedCrafts.Entry plan, int serial) {
        final CraftingJobV2<?> job = plan.getJob();
        this.serverCluster = null;
        this.serverPlan = plan;
        this.kind = plan.isWaitingForCpu() ? KIND_WAITING_FOR_CPU : KIND_PLANNING;
        this.name = "";
        this.serial = serial;
        this.isBusy = false;
        this.crafting = plan.getOutput();
        this.usedStorage = 0;
        this.storage = 0;
        this.coprocessors = 0;
        this.totalItems = 0;
        this.remainingItems = 0;
        this.craftingElapsedTime = 0;
        this.allowMode = CraftingAllow.ALLOW_ALL;
        this.isSuspended = false;
        this.sourcePlayer = plan.getSource() instanceof PlayerSource ps && ps.player != null
                ? ps.player.getCommandSenderName()
                : null;
        this.craftingLinkStandalone = false;
        this.priority = 0;
        this.planningSteps = job.getPlanningStepsTaken();
        this.planningRate = job.getPlanningRate();
        final IChatComponent status = job.getPlanningStatus();
        this.planningStatus = status != null ? IChatComponent.Serializer.func_150696_a(status) : "";
        this.dispatchRate = 0;
        this.dispatchDemand = 0;
    }

    public CraftingCPUStatus(NBTTagCompound i) {
        this.serverCluster = null;
        this.name = i.getString("name");
        this.serial = i.getInteger("serial");
        this.storage = i.getLong("storage");
        this.usedStorage = i.getLong("usedStorage");
        this.coprocessors = i.getLong("coprocessors");
        this.isBusy = i.getBoolean("isBusy");
        this.totalItems = i.getLong("totalItems");
        this.remainingItems = i.getLong("remainingItems");
        this.crafting = i.hasKey("crafting") ? IAEStack.fromNBTGeneric(i.getCompoundTag("crafting")) : null;
        this.allowMode = i.hasKey("allowMode") ? CraftingAllow.values()[i.getInteger("allowMode")]
                : CraftingAllow.ALLOW_ALL;
        this.craftingElapsedTime = i.hasKey("craftingElapsedTime") ? i.getLong("craftingElapsedTime") : 0;
        this.isSuspended = i.getBoolean("isSuspended");
        this.sourcePlayer = i.hasKey("sourcePlayer") ? i.getString("sourcePlayer") : null;
        this.craftingLinkStandalone = i.getBoolean("craftingLinkStandalone");
        this.priority = i.getInteger("priority");
        this.kind = i.getInteger("kind");
        this.serverPlan = null;
        this.planningSteps = i.getLong("planningSteps");
        this.planningRate = i.getLong("planningRate");
        this.planningStatus = i.getString("planningStatus");
        this.dispatchRate = i.getLong("dispatchRate");
        this.dispatchDemand = i.getLong("dispatchDemand");
    }

    public CraftingCPUStatus(ByteBuf packet) throws IOException {
        this(readNBTFromPacket(packet));
    }

    private static NBTTagCompound readNBTFromPacket(ByteBuf packet) throws IOException {
        final int size = packet.readInt();
        final byte[] tagBytes = new byte[size];
        packet.readBytes(tagBytes);
        final ByteArrayInputStream di = new ByteArrayInputStream(tagBytes);
        return CompressedStreamTools.read(new DataInputStream(di));
    }

    public void writeToNBT(NBTTagCompound i) {
        if (name != null && !name.isEmpty()) {
            i.setString("name", name);
        }
        i.setInteger("serial", serial);
        i.setLong("storage", storage);
        i.setLong("usedStorage", usedStorage);
        i.setLong("coprocessors", coprocessors);
        i.setBoolean("isBusy", isBusy);
        i.setLong("totalItems", totalItems);
        i.setLong("remainingItems", remainingItems);
        i.setLong("craftingElapsedTime", craftingElapsedTime);
        if (crafting != null) {
            NBTTagCompound stack = new NBTTagCompound();
            crafting.writeToNBTGeneric(stack);
            i.setTag("crafting", stack);
        }
        i.setInteger("allowMode", this.allowMode.ordinal());
        i.setBoolean("isSuspended", this.isSuspended);
        i.setBoolean("craftingLinkStandalone", this.craftingLinkStandalone);
        i.setInteger("priority", this.priority);
        if (this.sourcePlayer != null) {
            i.setString("sourcePlayer", this.sourcePlayer);
        }
        if (this.kind != KIND_CPU) {
            i.setInteger("kind", this.kind);
            i.setLong("planningSteps", this.planningSteps);
            i.setLong("planningRate", this.planningRate);
            if (!this.planningStatus.isEmpty()) {
                i.setString("planningStatus", this.planningStatus);
            }
        }
        if (this.isBusy) {
            i.setLong("dispatchRate", this.dispatchRate);
            i.setLong("dispatchDemand", this.dispatchDemand);
        }
    }

    public void writeToPacket(ByteBuf i) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final DataOutputStream data = new DataOutputStream(bytes);

        NBTTagCompound tag = new NBTTagCompound();
        this.writeToNBT(tag);
        CompressedStreamTools.write(tag, data);

        final byte[] tagBytes = bytes.toByteArray();
        final int size = tagBytes.length;

        i.writeInt(size);
        i.writeBytes(tagBytes);
    }

    @Nullable
    public ICraftingCPU getServerCluster() {
        return serverCluster;
    }

    public String getName() {
        return name;
    }

    public int getSerial() {
        return serial;
    }

    public long getStorage() {
        return storage;
    }

    public long getUsedStorage() {
        return usedStorage;
    }

    public long getCoprocessors() {
        return coprocessors;
    }

    public long getTotalItems() {
        return totalItems;
    }

    public long getRemainingItems() {
        return remainingItems;
    }

    public IAEStack<?> getCrafting() {
        return crafting;
    }

    public boolean isBusy() {
        return isBusy;
    }

    public CraftingAllow allowMode() {
        return allowMode;
    }

    public long getCraftingElapsedTime() {
        return craftingElapsedTime;
    }

    public boolean isSuspended() {
        return isSuspended;
    }

    public String getSourcePlayer() {
        return sourcePlayer;
    }

    public boolean isCraftingLinkStandalone() {
        return craftingLinkStandalone;
    }

    public int getPriority() {
        return priority;
    }

    /// [#KIND_CPU], [#KIND_PLANNING] or [#KIND_WAITING_FOR_CPU].
    public int getKind() {
        return kind;
    }

    public boolean isPlan() {
        return kind != KIND_CPU;
    }

    /// On the server, the plan this entry shows, if it is one.
    public PlannedCrafts.@Nullable Entry getServerPlan() {
        return serverPlan;
    }

    public long getPlanningSteps() {
        return planningSteps;
    }

    /// Planning steps per second.
    public long getPlanningRate() {
        return planningRate;
    }

    /// The compute policy's status line for a plan, formatted for display, or empty.
    public String getPlanningStatus() {
        if (planningStatus.isEmpty()) {
            return "";
        }
        try {
            return IChatComponent.Serializer.func_150699_a(planningStatus).getFormattedText();
        } catch (RuntimeException e) {
            return "";
        }
    }

    /// Operations dispatched over the last second: see [CraftingCPUCluster#getDispatchRate].
    public long getDispatchRate() {
        return dispatchRate;
    }

    /// Operations per second needed to dispatch without delay: see [CraftingCPUCluster#getDispatchDemand].
    public long getDispatchDemand() {
        return dispatchDemand;
    }

    @Override
    public int compareTo(CraftingCPUStatus o) {
        final int a = ItemSorters.compareLong(o.getCoprocessors(), this.getCoprocessors());
        if (a != 0) {
            return a;
        }
        return ItemSorters.compareLong(o.getStorage(), this.getStorage());
    }

    public String formatCoprocessors() {
        return NumberFormat.getInstance().format(getCoprocessors());
    }

    public String formatShorterCoprocessors() {
        return NUMBER_CONVERTER.toWideReadableForm(getCoprocessors());
    }

    public String formatStorage() {
        return Platform.formatByteDouble(getStorage());
    }

    public String formatUsedStorage() {
        return Platform.formatByteDouble(getUsedStorage());
    }
}
