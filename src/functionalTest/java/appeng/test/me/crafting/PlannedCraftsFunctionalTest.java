package appeng.test.me.crafting;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;

import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldSettings.GameType;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.DimensionManager;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import appeng.api.config.CraftingMode;
import appeng.api.networking.crafting.compute.CraftingComputePolicies;
import appeng.api.networking.crafting.compute.ICraftingComputePolicy;
import appeng.api.networking.crafting.compute.ICraftingPlanningJob;
import appeng.api.networking.security.PlayerSource;
import appeng.crafting.v2.CraftingJobV2;
import appeng.me.cache.PlannedCrafts;
import appeng.test.DummySaveHandler;
import appeng.test.mockme.MockAESystem;
import appeng.util.item.AEItemStack;

class PlannedCraftsFunctionalTest {

    private static final int DIMENSION = 258;
    private static World world;

    @BeforeAll
    static void createWorld() {
        if (!DimensionManager.isDimensionRegistered(DIMENSION)) {
            DimensionManager.registerProviderType(DIMENSION, WorldProviderSurface.class, false);
            DimensionManager.registerDimension(DIMENSION, DIMENSION);
        }
        world = new WorldServer(
                MinecraftServer.getServer(),
                new DummySaveHandler(),
                "PlannedCraftsTestWorld",
                DIMENSION,
                new WorldSettings(DIMENSION, GameType.SURVIVAL, false, false, WorldType.DEFAULT),
                MinecraftServer.getServer().theProfiler) {

            @Override
            public File getChunkSaveLocation() {
                return new File("dummy-ignoreme");
            }
        };
    }

    @AfterEach
    void clearPolicy() {
        CraftingComputePolicies.clear();
    }

    private static final ItemStack[] CHAIN = { new ItemStack(Items.diamond), new ItemStack(Items.emerald),
            new ItemStack(Items.gold_ingot), new ItemStack(Items.iron_ingot), new ItemStack(Items.redstone),
            new ItemStack(Items.glowstone_dust), new ItemStack(Items.stick) };

    /// A network with a chain of 6 processing patterns from diamonds to sticks, and `diamonds` in storage.
    private static MockAESystem network(int diamonds) {
        final MockAESystem aeSystem = new MockAESystem(world);
        for (int i = 0; i + 1 < CHAIN.length; i++) {
            aeSystem.newProcessingPattern().addInput(CHAIN[i]).addOutput(CHAIN[i + 1]).buildAndAdd();
        }
        aeSystem.cgCache.setMockPatternsFromMethods();
        if (diamonds > 0) {
            aeSystem.addStoredItem(new ItemStack(Items.diamond, diamonds));
        }
        return aeSystem;
    }

    private static CraftingJobV2<?> begin(MockAESystem aeSystem) {
        final Object job = aeSystem.cgCache.beginCraftingJob(
                world,
                aeSystem.grid,
                aeSystem.dummyActionSource,
                AEItemStack.create(new ItemStack(Items.stick, 4)),
                CraftingMode.STANDARD,
                false,
                null);
        return (CraftingJobV2<?>) job;
    }

    private static void finish(CraftingJobV2<?> job) {
        for (int i = 0; i < 10_000 && job.simulateFor(1_000); i++) {}
    }

    private static PlayerSource player() {
        return new PlayerSource(null, null);
    }

    @Test
    void begunPlansAreListedUntilCalculated() {
        final MockAESystem aeSystem = network(64);
        final PlannedCrafts planned = aeSystem.cgCache.getPlannedCrafts();

        final CraftingJobV2<?> job = begin(aeSystem);
        final int listed = planned.getEntries().size();
        final boolean sameJob = listed == 1 && planned.getEntries().get(0).getJob() == job;
        finish(job);
        aeSystem.cgCache.onUpdateTick();

        assertAll(
                () -> assertEquals(1, listed),
                () -> assertTrue(sameJob),
                () -> assertTrue(planned.getEntries().isEmpty()));
    }

    @Test
    void aPlanWithNoFreeCpuWaitsForOne() {
        final MockAESystem aeSystem = network(64);
        final PlannedCrafts planned = aeSystem.cgCache.getPlannedCrafts();
        final CraftingJobV2<?> job = begin(aeSystem);

        assertTrue(planned.startWhenPlanned(job, player(), false));
        finish(job);
        aeSystem.cgCache.onUpdateTick();

        assertAll(
                () -> assertFalse(job.isSimulation()),
                () -> assertEquals(1, planned.getEntries().size()),
                () -> assertTrue(planned.getEntries().get(0).isWaitingForCpu()),
                () -> assertTrue(planned.getEntries().get(0).isStartWhenPlanned()));
    }

    @Test
    void aPlanMissingIngredientsIsDropped() {
        final MockAESystem aeSystem = network(0);
        final PlannedCrafts planned = aeSystem.cgCache.getPlannedCrafts();
        final CraftingJobV2<?> job = begin(aeSystem);

        planned.startWhenPlanned(job, player(), false);
        finish(job);
        aeSystem.cgCache.onUpdateTick();

        assertAll(() -> assertTrue(job.isSimulation()), () -> assertTrue(planned.getEntries().isEmpty()));
    }

    @Test
    void cancellingAPlanStopsIt() {
        final MockAESystem aeSystem = network(64);
        final PlannedCrafts planned = aeSystem.cgCache.getPlannedCrafts();
        final CraftingJobV2<?> job = begin(aeSystem);

        planned.cancel(planned.getEntries().get(0));

        assertAll(() -> assertTrue(job.isCancelled()), () -> assertTrue(planned.getEntries().isEmpty()));
    }

    @Test
    void aCalculatedPlanCannotBeQueued() {
        final MockAESystem aeSystem = network(64);
        final PlannedCrafts planned = aeSystem.cgCache.getPlannedCrafts();
        final CraftingJobV2<?> job = begin(aeSystem);
        finish(job);
        aeSystem.cgCache.onUpdateTick();

        assertFalse(planned.startWhenPlanned(job, player(), false));
    }

    @Test
    void planningRateIsStepsOverTheLastSecond() {
        CraftingComputePolicies.register(new EveryFourthTickPolicy());
        final MockAESystem aeSystem = network(64);
        final CraftingJobV2<?> job = begin(aeSystem);
        final long start = world.getTotalWorldTime();

        // Slices at world times start to start + 20, with a step in 6 of them.
        for (int tick = 0; tick <= 20; tick++) {
            world.getWorldInfo().incrementTotalWorldTime(start + tick);
            job.simulateFor(1_000);
        }

        assertAll(
                () -> assertFalse(job.isDone(), "The plan should take more than 6 steps"),
                () -> assertEquals(5, job.getPlanningRate(), "5 steps after the first sample, over 20 ticks"));
    }

    @Test
    void theEntryShowsItsJob() {
        final MockAESystem aeSystem = network(64);
        final CraftingJobV2<?> job = begin(aeSystem);
        final PlannedCrafts.Entry entry = aeSystem.cgCache.getPlannedCrafts().getEntries().get(0);

        assertAll(
                () -> assertSame(job, entry.getJob()),
                () -> assertEquals(4, entry.getOutput().getStackSize()),
                () -> assertFalse(entry.isStartWhenPlanned()),
                () -> assertFalse(entry.isWaitingForCpu()));
    }

    private static final class EveryFourthTickPolicy implements ICraftingComputePolicy {

        private int slices;

        @Override
        public long grantPlanningSteps(ICraftingPlanningJob job) {
            return this.slices++ % 4 == 0 ? 1 : 0;
        }

        @Override
        public void reportPlanningSteps(ICraftingPlanningJob job, long steps, boolean overtime) {}
    }
}
