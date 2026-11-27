package appeng.me.cluster.implementations;

import java.util.Collection;

import net.minecraft.world.World;

import org.jspecify.annotations.Nullable;

import appeng.api.networking.security.IActionHost;
import appeng.api.util.WorldCoord;

/// A machine on an ME network that provides crafting CPUs without being made of crafting CPU blocks. The network
/// finds the host's CPUs by asking every grid machine that implements this interface.
///
/// A host owns its CPUs: it creates them, saves their jobs with its own NBT through
/// [HostedCraftingCPUCluster#writeToNBT] and [HostedCraftingCPUCluster#readFromNBT], decides how much each may
/// dispatch, and gets rid of them with [HostedCraftingCPUCluster#dispose]. Whenever the set of CPUs it returns
/// changes, it posts [appeng.api.networking.events.MENetworkCraftingCpuChange] on its grid.
///
/// The interface must be implemented by the object the host's grid node reports as its machine. For a GregTech
/// machine, that is the MetaTileEntity passed to its `AENetworkProxy`.
public interface ICraftingCPUHost extends IActionHost {

    /// The CPUs this host provides now. Destroyed CPUs are ignored.
    Collection<? extends HostedCraftingCPUCluster> getHostedCPUs();

    World getHostWorld();

    /// Where the items of a disposed CPU's job are dropped if the network cannot take them back.
    WorldCoord getHostLocation();

    /// How many operations `cpu` may perform this tick: [CraftingCPUCluster#computeOperationBudget].
    int grantOperations(HostedCraftingCPUCluster cpu);

    /// The operations `cpu` performed this tick, at most what [#grantOperations] allowed.
    default void operationsUsed(HostedCraftingCPUCluster cpu, int used) {}

    /// `cpu`'s job changed, so the host should be saved.
    void markHostDirty();

    /// The name shown for `cpu` in the crafting status screens, or null for none.
    default @Nullable String getHostedCPUName(HostedCraftingCPUCluster cpu) {
        return null;
    }
}
