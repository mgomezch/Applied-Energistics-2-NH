package appeng.me.cluster.implementations;

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedList;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;

import org.jspecify.annotations.Nullable;

import appeng.api.networking.IGrid;
import appeng.api.networking.IGridHost;
import appeng.api.networking.IGridNode;
import appeng.api.networking.events.MENetworkCraftingCpuChange;
import appeng.api.networking.security.MachineSource;
import appeng.api.util.WorldCoord;
import appeng.hooks.CraftingNotificationManager;
import appeng.tile.crafting.TileCraftingTile;

/// A crafting CPU provided by an [ICraftingCPUHost] instead of a multiblock of crafting CPU blocks.
///
/// It is a [CraftingCPUCluster], so everything that expects a CPU to be one (AE2's own screens and planners, and other
/// mods' integrations) works with it unchanged. What a stock CPU gets from its blocks, this one gets from its host:
/// the network, the world, persistence, and its capacities, which the host sets with [#setAvailableStorage] and
/// [#setCoProcessors] and may change at any time. A job is accepted only if it fits the storage available when it is
/// submitted, and is never cancelled because the storage shrinks later.
public class HostedCraftingCPUCluster extends CraftingCPUCluster {

    protected final ICraftingCPUHost host;

    public HostedCraftingCPUCluster(final ICraftingCPUHost host) {
        super(host.getHostLocation(), host.getHostLocation());
        this.host = host;
        this.machineSrc = new MachineSource(host);
    }

    public ICraftingCPUHost getHost() {
        return this.host;
    }

    /// Sets the storage, in bytes, that jobs submitted from now on may use.
    public void setAvailableStorage(final long bytes) {
        this.availableStorage = Math.max(0, bytes);
    }

    /// Sets the co-processing value shown for this CPU and used to rank CPUs when a job is submitted. It does not
    /// limit dispatch, which the host decides in [ICraftingCPUHost#grantOperations].
    public void setCoProcessors(final int coProcessors) {
        this.accelerator = Math.max(0, coProcessors);
    }

    /// Ends this CPU for good, when its host is removed: cancels the job, returns its items to the network, drops at
    /// the host what the network does not take, and removes the CPU from the network.
    public void dispose() {
        if (this.isDestroyed) {
            return;
        }
        this.cancel();
        final World world = this.getWorld();
        if (world != null && !this.getInventory().isEmpty()) {
            final LinkedList<WorldCoord> places = new LinkedList<>();
            places.add(this.host.getHostLocation());
            TileCraftingTile.spillInventory(world, this.getInventory(), places);
        }
        this.destroy();
    }

    @Override
    protected int computeOperationBudget() {
        return this.host.grantOperations(this);
    }

    @Override
    protected void onOperationsUsed(final int used) {
        this.host.operationsUsed(this, used);
    }

    @Override
    public boolean isActive() {
        if (this.isDestroyed) {
            return false;
        }
        final IGridNode node = this.host.getActionableNode();
        return node != null && node.isActive();
    }

    @Override
    protected boolean isCoreActive() {
        return this.isActive();
    }

    @Override
    public @Nullable IGrid getGrid() {
        final IGridNode node = this.host.getActionableNode();
        return node != null ? node.getGrid() : null;
    }

    @Override
    protected World getWorld() {
        return this.host.getHostWorld();
    }

    @Override
    protected void markCoreDirty() {
        this.host.markHostDirty();
    }

    @Override
    public void updateName() {
        final String name = this.host.getHostedCPUName(this);
        this.myName = name != null ? name : "";
    }

    @Override
    public void destroy() {
        if (this.isDestroyed) {
            return;
        }
        this.isDestroyed = true;
        CraftingNotificationManager.unregister(this.unreadNotifications);
        final IGridNode node = this.host.getActionableNode();
        if (node != null && node.getGrid() != null) {
            node.getGrid().postEvent(new MENetworkCraftingCpuChange(node));
        }
    }

    /// Hosted CPUs have no blocks.
    @Override
    public Iterator<IGridHost> getTiles() {
        return Collections.emptyIterator();
    }

    @Override
    public void updateStatus(final boolean updateGrid) {}

    /// A hosted CPU is never broken up: its host calls [#dispose] instead.
    @Override
    public void breakCluster() {}

    @Override
    public boolean isCoreInvalid() {
        return false;
    }

    /// The host saves the job with its own NBT, through [#writeToNBT].
    @Override
    public void storeJobInCore() {}

    /// Restores a job saved with [#writeToNBT]. Call it only once the host's world is set, since the patterns of
    /// the job are looked up in it.
    @Override
    public void readFromNBT(final NBTTagCompound data) {
        super.readFromNBT(data);
        this.updateName();
    }
}
