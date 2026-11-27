package appeng.api.networking.crafting.compute;

import net.minecraft.world.World;

import appeng.api.networking.IGrid;
import appeng.api.networking.security.BaseActionSource;
import appeng.api.storage.data.IAEStack;

/// A crafting plan being calculated, as a [ICraftingComputePolicy] sees it.
///
/// Both of AE2's planners implement this: the standard one, which calculates a plan a slice at a time over several
/// ticks, and the lite one, which calculates the whole plan at once.
public interface ICraftingPlanningJob {

    /// The network the plan is for.
    IGrid getPlanningGrid();

    World getPlanningWorld();

    /// Who asked for the plan: a player at a terminal ([appeng.api.networking.security.PlayerSource]), or a machine,
    /// such as an interface with a crafting card or a level maintainer.
    BaseActionSource getPlanningSource();

    /// What the plan crafts, with the requested amount as its stack size.
    IAEStack<?> getPlanningOutput();

    /// The planning steps taken so far, metered or not.
    long getPlanningStepsTaken();

    /// The planning steps taken over about the last second, as steps per second. 0 for a plan calculated at once.
    default long getPlanningRate() {
        return 0;
    }
}
