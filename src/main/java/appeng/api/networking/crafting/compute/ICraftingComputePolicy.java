package appeng.api.networking.crafting.compute;

import net.minecraft.util.IChatComponent;

import org.jspecify.annotations.Nullable;

/// Lets another mod make crafting cost compute capacity: how fast plans are calculated, and how crafting CPU blocks
/// count. At most one policy is registered, with [CraftingComputePolicies#register]. With none, AE2 behaves as if
/// this interface did not exist.
///
/// How fast running jobs are dispatched is not part of the policy. CPUs provided by other mods decide that
/// themselves, see [appeng.me.cluster.implementations.HostedCraftingCPUCluster].
///
/// All methods are called on the server thread.
public interface ICraftingComputePolicy {

    /// Returned by [#grantPlanningSteps] to stop a plan: the job fails, with [#getPlanningStatus] as its reason.
    long REFUSE = -1;

    /// How many planning steps `job` may take now. Called before each slice of planning, normally once a tick for
    /// each plan in progress.
    ///
    /// A step is one call to the standard planner's `CraftingContext.doWork()`. The slice also stops when AE2's own
    /// time budget for the tick runs out, so the steps taken may be fewer than granted. Return 0 to make the job wait
    /// a tick, [Long#MAX_VALUE] for no limit, or [#REFUSE].
    long grantPlanningSteps(ICraftingPlanningJob job);

    /// Reports the steps `job` took in a slice.
    ///
    /// `overtime` is true for steps taken without asking [#grantPlanningSteps] first. This happens when something
    /// demands a plan at once: a caller of `Future.get()` on the job, or the lite planner, which calculates the whole
    /// plan when the job is created. Those steps are already spent, so a policy can only charge them afterwards. For
    /// the lite planner, a step is one pattern used in the plan.
    void reportPlanningSteps(ICraftingPlanningJob job, long steps, boolean overtime);

    /// `job` finished, failed or was cancelled, and no more steps will be reported for it.
    default void planningEnded(ICraftingPlanningJob job) {}

    /// One line about why `job` is planning at the speed it is, shown to a player waiting for the plan, or null for
    /// none.
    default @Nullable IChatComponent getPlanningStatus(ICraftingPlanningJob job) {
        return null;
    }

    /// Whether crafting CPU blocks placed from now on are metered. A metered block's storage and co-processing
    /// count through [#effectiveStorage] and [#effectiveCoProcessors]. Blocks placed while this returns false, or
    /// before any policy was registered, are legacy blocks and keep their full value.
    default boolean meterNewCraftingBlocks() {
        return false;
    }

    /// A stock crafting CPU's storage, in bytes, given the storage of its legacy and its metered blocks.
    default long effectiveStorage(long legacyBytes, long meteredBytes) {
        return legacyBytes + meteredBytes;
    }

    /// A stock crafting CPU's co-processing value, given the value of its legacy and its metered blocks.
    default int effectiveCoProcessors(int legacy, int metered) {
        return legacy + metered;
    }
}
