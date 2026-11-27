package appeng.test.me.crafting;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.init.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import appeng.api.networking.crafting.compute.CraftingComputePolicies;
import appeng.api.networking.crafting.compute.ICraftingComputePolicy;
import appeng.api.networking.crafting.compute.ICraftingPlanningJob;
import appeng.api.util.WorldCoord;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.tile.crafting.TileCraftingTile;

class MeteredCraftingBlocksFunctionalTest {

    @AfterEach
    void clearPolicy() {
        CraftingComputePolicies.clear();
    }

    @Test
    void withoutPolicyLegacyAndMeteredBlocksCountInFull() {
        final TestCluster cpu = new TestCluster();
        cpu.add(storage(1024, false));
        cpu.add(storage(4096, true));
        cpu.add(accelerator(4, false));
        cpu.add(accelerator(16, true));

        assertAll(
                () -> assertEquals(5120, cpu.getAvailableStorage()),
                () -> assertEquals(20, cpu.getCoProcessors()),
                () -> assertTrue(cpu.hasLegacyBlocks()));
    }

    @Test
    void policyWeighsMeteredBlocksOnly() {
        CraftingComputePolicies.register(new QuarteringPolicy(false));
        final TestCluster cpu = new TestCluster();
        cpu.add(storage(1024, false));
        cpu.add(storage(4096, true));
        cpu.add(accelerator(4, false));
        cpu.add(accelerator(16, true));

        assertAll(
                () -> assertEquals(1024 + 1024, cpu.getAvailableStorage()),
                () -> assertEquals(4 + 4, cpu.getCoProcessors()));
    }

    @Test
    void allMeteredClusterHasNoLegacyBlocks() {
        CraftingComputePolicies.register(new QuarteringPolicy(true));
        final TestCluster cpu = new TestCluster();
        cpu.add(storage(4096, true));
        cpu.add(accelerator(16, true));

        assertFalse(cpu.hasLegacyBlocks());
    }

    @Test
    void placementIsMeteredOnlyWhileThePolicySaysSo() {
        final TileCraftingTile before = new TileCraftingTile();
        before.onPlacement(new ItemStack(Blocks.stone), null, 0);

        CraftingComputePolicies.register(new QuarteringPolicy(true));
        final TileCraftingTile after = new TileCraftingTile();
        after.onPlacement(new ItemStack(Blocks.stone), null, 0);

        assertAll(() -> assertFalse(before.isComputeMetered()), () -> assertTrue(after.isComputeMetered()));
    }

    @Test
    void meteringSurvivesSaving() {
        CraftingComputePolicies.register(new QuarteringPolicy(true));
        final TileCraftingTile placed = new TileCraftingTile();
        placed.onPlacement(new ItemStack(Blocks.stone), null, 0);
        final NBTTagCompound saved = new NBTTagCompound();
        placed.writeToNBT_TileCraftingTile(saved);

        final TileCraftingTile loaded = new TileCraftingTile();
        loaded.readFromNBT_TileCraftingTile(saved);
        final TileCraftingTile legacy = new TileCraftingTile();
        legacy.readFromNBT_TileCraftingTile(new NBTTagCompound());

        assertAll(() -> assertTrue(loaded.isComputeMetered()), () -> assertFalse(legacy.isComputeMetered()));
    }

    private static TestTile storage(long bytes, boolean metered) {
        return new TestTile(bytes, 0, metered);
    }

    private static TestTile accelerator(int value, boolean metered) {
        return new TestTile(0, value, metered);
    }

    private static final class TestCluster extends CraftingCPUCluster {

        private TestCluster() {
            super(new WorldCoord(0, 0, 0), new WorldCoord(0, 0, 0));
        }

        private void add(TileCraftingTile tile) {
            this.addTile(tile);
        }
    }

    /// A crafting block that needs no world.
    private static final class TestTile extends TileCraftingTile {

        private final long bytes;
        private final int coProcessors;
        private final boolean metered;

        private TestTile(long bytes, int coProcessors, boolean metered) {
            this.bytes = bytes;
            this.coProcessors = coProcessors;
            this.metered = metered;
        }

        @Override
        public boolean isStorage() {
            return this.bytes > 0;
        }

        @Override
        public long getStorageBytes() {
            return this.bytes;
        }

        @Override
        public boolean isAccelerator() {
            return this.coProcessors > 0;
        }

        @Override
        public int acceleratorValue() {
            return this.coProcessors;
        }

        @Override
        public boolean isComputeMetered() {
            return this.metered;
        }

        @Override
        public void markDirty() {}
    }

    private static final class QuarteringPolicy implements ICraftingComputePolicy {

        private final boolean meterNew;

        private QuarteringPolicy(boolean meterNew) {
            this.meterNew = meterNew;
        }

        @Override
        public long grantPlanningSteps(ICraftingPlanningJob job) {
            return Long.MAX_VALUE;
        }

        @Override
        public void reportPlanningSteps(ICraftingPlanningJob job, long steps, boolean overtime) {}

        @Override
        public boolean meterNewCraftingBlocks() {
            return this.meterNew;
        }

        @Override
        public long effectiveStorage(long legacyBytes, long meteredBytes) {
            return legacyBytes + meteredBytes / 4;
        }

        @Override
        public int effectiveCoProcessors(int legacy, int metered) {
            return legacy + metered / 4;
        }
    }
}
