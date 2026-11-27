package appeng.test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;

import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.IChatComponent;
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

import appeng.api.networking.crafting.compute.CraftingComputePolicies;
import appeng.api.networking.crafting.compute.ICraftingComputePolicy;
import appeng.api.networking.crafting.compute.ICraftingPlanningJob;
import appeng.crafting.v2.CraftingJobV2;
import appeng.test.mockme.MockAESystem;

class CraftingComputePolicyTests {

    private static final int DIMENSION = 257;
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
                "ComputePolicyTestWorld",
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

    /// A chain of 6 processing patterns, so that a plan takes a few dozen steps.
    private static CraftingJobV2 chainJob() {
        final MockAESystem aeSystem = new MockAESystem(world);
        final ItemStack[] chain = { new ItemStack(Items.diamond), new ItemStack(Items.emerald),
                new ItemStack(Items.gold_ingot), new ItemStack(Items.iron_ingot), new ItemStack(Items.redstone),
                new ItemStack(Items.glowstone_dust), new ItemStack(Items.stick) };
        for (int i = 0; i + 1 < chain.length; i++) {
            aeSystem.newProcessingPattern().addInput(chain[i]).addOutput(chain[i + 1]).buildAndAdd();
        }
        aeSystem.addStoredItem(new ItemStack(Items.diamond, 64));
        return aeSystem.makeCraftingJob(new ItemStack(Items.stick, 4));
    }

    private static int ticksToFinish(CraftingJobV2 job) {
        int ticks = 0;
        while (ticks < 10_000 && job.simulateFor(1_000)) {
            ticks++;
        }
        return ticks + 1;
    }

    @Test
    void withoutPolicyAPlanFinishesInOneSlice() {
        final CraftingJobV2 job = chainJob();

        assertEquals(1, ticksToFinish(job));
        assertTrue(job.isDone());
        assertFalse(job.isCancelled());
        assertTrue(job.getPlanningStepsTaken() > 6, "A 6-pattern chain should take more than 6 steps");
    }

    @Test
    void grantedStepsBoundEachSlice() {
        final CountingPolicy policy = new CountingPolicy(1);
        CraftingComputePolicies.register(policy);
        final CraftingJobV2 job = chainJob();

        final int ticks = ticksToFinish(job);

        assertAll(
                () -> assertTrue(job.isDone()),
                () -> assertFalse(job.isCancelled()),
                () -> assertEquals(job.getPlanningStepsTaken(), ticks, "One step a slice"),
                () -> assertEquals(job.getPlanningStepsTaken(), policy.meteredSteps),
                () -> assertEquals(0, policy.overtimeSteps),
                () -> assertEquals(1, policy.ended));
    }

    @Test
    void zeroGrantWaitsWithoutWork() {
        final CountingPolicy policy = new CountingPolicy(0);
        CraftingComputePolicies.register(policy);
        final CraftingJobV2 job = chainJob();

        for (int i = 0; i < 5; i++) {
            assertTrue(job.simulateFor(1_000), "The job must still need work");
        }

        assertAll(
                () -> assertEquals(0, job.getPlanningStepsTaken()),
                () -> assertFalse(job.isDone()),
                () -> assertEquals(0, policy.ended));
    }

    @Test
    void refusalFailsThePlanWithTheStatusAsReason() {
        final CountingPolicy policy = new CountingPolicy(ICraftingComputePolicy.REFUSE);
        CraftingComputePolicies.register(policy);
        final CraftingJobV2 job = chainJob();

        assertFalse(job.simulateFor(1_000));

        assertAll(
                () -> assertTrue(job.isCancelled()),
                () -> assertEquals("No compute", job.getErrorMessage()),
                () -> assertEquals(1, policy.ended));
    }

    @Test
    void getIsOvertime() throws Exception {
        final CountingPolicy policy = new CountingPolicy(0);
        CraftingComputePolicies.register(policy);
        final CraftingJobV2 job = chainJob();

        job.get();

        assertAll(
                () -> assertTrue(job.isDone()),
                () -> assertFalse(job.isCancelled()),
                () -> assertEquals(0, policy.meteredSteps),
                () -> assertEquals(job.getPlanningStepsTaken(), policy.overtimeSteps),
                () -> assertEquals(1, policy.ended));
    }

    private static final class CountingPolicy implements ICraftingComputePolicy {

        private final long grant;
        private long meteredSteps;
        private long overtimeSteps;
        private int ended;

        private CountingPolicy(long grant) {
            this.grant = grant;
        }

        @Override
        public long grantPlanningSteps(ICraftingPlanningJob job) {
            return this.grant;
        }

        @Override
        public void reportPlanningSteps(ICraftingPlanningJob job, long steps, boolean overtime) {
            if (overtime) {
                this.overtimeSteps += steps;
            } else {
                this.meteredSteps += steps;
            }
        }

        @Override
        public void planningEnded(ICraftingPlanningJob job) {
            this.ended++;
        }

        @Override
        public IChatComponent getPlanningStatus(ICraftingPlanningJob job) {
            return new ChatComponentText("No compute");
        }
    }
}
