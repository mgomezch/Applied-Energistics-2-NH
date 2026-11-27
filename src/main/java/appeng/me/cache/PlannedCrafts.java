package appeng.me.cache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.IChatComponent;

import org.jspecify.annotations.Nullable;

import appeng.api.networking.crafting.ICraftingLink;
import appeng.api.networking.security.BaseActionSource;
import appeng.api.networking.security.PlayerSource;
import appeng.api.storage.data.IAEStack;
import appeng.core.localization.PlayerMessages;
import appeng.crafting.v2.CraftingJobV2;

/// The crafting plans being calculated on one network, and the ones a player asked to start as soon as they are
/// calculated.
///
/// Every plan begun through [CraftingGridCache#beginCraftingJob] with the standard planner is listed here until it
/// is calculated, so that crafting status terminals can show it. Whoever began it collects the result as usual. A
/// player can also hand a plan in progress over with [#startWhenPlanned]: it is then submitted to a CPU as soon as it
/// is calculated, or as soon as one is free, and the player is told what happened.
public final class PlannedCrafts {

    /// How often a calculated plan waiting for a free CPU tries again, in ticks.
    private static final int RETRY_TICKS = 20;

    /// A plan being calculated, or calculated and waiting for a CPU.
    public static final class Entry {

        private final CraftingJobV2<?> job;
        private @Nullable BaseActionSource startSource;
        private boolean followCraft;
        private boolean waitingForCpu;

        private Entry(final CraftingJobV2<?> job) {
            this.job = job;
        }

        public CraftingJobV2<?> getJob() {
            return this.job;
        }

        public IAEStack<?> getOutput() {
            return this.job.getPlanningOutput();
        }

        /// Whoever began the plan.
        public BaseActionSource getSource() {
            return this.job.getPlanningSource();
        }

        /// Whether the plan is submitted to a CPU as soon as it is calculated.
        public boolean isStartWhenPlanned() {
            return this.startSource != null;
        }

        /// Whether the plan is calculated and waiting for a free CPU.
        public boolean isWaitingForCpu() {
            return this.waitingForCpu;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private long ticks;

    /// Lists a plan that has just been begun.
    void track(final CraftingJobV2<?> job) {
        this.entries.add(new Entry(job));
    }

    /// Submits `job` to a CPU as soon as it is calculated, on behalf of `src`, who must be a player. Returns false if
    /// the plan is not listed here, for example because it is already calculated.
    public boolean startWhenPlanned(final CraftingJobV2<?> job, final PlayerSource src, final boolean followCraft) {
        for (final Entry entry : this.entries) {
            if (entry.job == job) {
                if (job.isDone() && !entry.isStartWhenPlanned()) {
                    return false;
                }
                entry.startSource = src;
                entry.followCraft = followCraft;
                return true;
            }
        }
        return false;
    }

    /// Cancels a listed plan, whether it is being calculated or waiting for a CPU.
    public void cancel(final Entry entry) {
        entry.job.cancel(true);
        this.entries.remove(entry);
    }

    public List<Entry> getEntries() {
        return Collections.unmodifiableList(this.entries);
    }

    void tick(final CraftingGridCache cache) {
        final boolean retry = this.ticks++ % RETRY_TICKS == 0;
        final Iterator<Entry> it = this.entries.iterator();
        while (it.hasNext()) {
            final Entry entry = it.next();
            final CraftingJobV2<?> job = entry.job;
            if (!job.isDone()) {
                continue;
            }
            if (!entry.isStartWhenPlanned()) {
                it.remove();
                continue;
            }
            if (job.isCancelled()) {
                final String reason = job.getErrorMessage();
                tell(
                        entry,
                        PlayerMessages.PlannedCraftFailed
                                .toChat(outputName(entry), reason == null || reason.isEmpty() ? "-" : reason));
                it.remove();
                continue;
            }
            if (job.isSimulation()) {
                tell(entry, PlayerMessages.PlannedCraftMissing.toChat(outputName(entry)));
                it.remove();
                continue;
            }
            if (entry.waitingForCpu && !retry) {
                continue;
            }
            final ICraftingLink link = cache.submitJob(job, null, null, true, entry.startSource, entry.followCraft);
            if (link != null) {
                tell(entry, PlayerMessages.PlannedCraftStarted.toChat(outputName(entry)));
                it.remove();
            } else if (!entry.waitingForCpu) {
                entry.waitingForCpu = true;
                tell(entry, PlayerMessages.PlannedCraftWaitingForCpu.toChat(outputName(entry)));
            }
        }
    }

    private static IChatComponent outputName(final Entry entry) {
        final IAEStack<?> output = entry.getOutput();
        return new ChatComponentText(output.getStackSize() + " " + output.getDisplayName());
    }

    private static void tell(final Entry entry, final IChatComponent message) {
        if (entry.startSource instanceof PlayerSource player && player.player != null) {
            final EntityPlayer who = player.player;
            who.addChatMessage(message);
        }
    }
}
