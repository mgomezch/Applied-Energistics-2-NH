package appeng.test.me.crafting;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import net.minecraft.init.Blocks;
import net.minecraft.inventory.InventoryCrafting;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.World;
import net.minecraftforge.common.util.ForgeDirection;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import appeng.api.AEApi;
import appeng.api.config.Actionable;
import appeng.api.networking.IGridHost;
import appeng.api.networking.IGridNode;
import appeng.api.networking.crafting.ICraftingGrid;
import appeng.api.networking.crafting.ICraftingMedium;
import appeng.api.networking.crafting.ICraftingPatternDetails;
import appeng.api.networking.energy.IEnergyGrid;
import appeng.api.util.AECableType;
import appeng.api.util.WorldCoord;
import appeng.helpers.PatternHelper;
import appeng.me.Grid;
import appeng.me.GridNode;
import appeng.me.cache.CraftingGridCache;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import appeng.me.cluster.implementations.HostedCraftingCPUCluster;
import appeng.me.cluster.implementations.ICraftingCPUHost;
import appeng.test.mockme.MockGridBlock;
import appeng.util.inv.MEInventoryCrafting;
import appeng.util.item.AEItemStack;

class HostedCraftingCPUClusterFunctionalTest {

    private TestHost host;
    private Grid grid;
    private CraftingGridCache cache;
    private TestCPU cpu;
    private AcceptingMedium medium;
    private ICraftingPatternDetails pattern;
    private IEnergyGrid energy;

    @BeforeEach
    void setUp() {
        host = new TestHost();
        grid = new Grid(new GridNode(new HostBlock(host)));
        host.node = grid.getPivot();
        cache = grid.getCache(ICraftingGrid.class);
        cpu = new TestCPU(host);
        host.cpus.add(cpu);
        medium = new AcceptingMedium();
        pattern = processingPattern();
        cache.addCraftingOption(medium, pattern);
        energy = (IEnergyGrid) Proxy.newProxyInstance(
                IEnergyGrid.class.getClassLoader(),
                new Class<?>[] { IEnergyGrid.class },
                (proxy, method, args) -> {
                    if (!method.getName().equals("extractAEPower")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    return args[0];
                });
    }

    @AfterEach
    void tearDown() {
        cpu.destroy();
        grid.getPivot().destroy();
    }

    @Test
    void dispatchFollowsTheHostsGrantEveryTick() {
        host.grant = 3;
        cpu.prepare(pattern, 64);

        tick();
        tick();

        assertAll(
                () -> assertEquals(6, medium.pushes, "A stock CPU would wait three ticks after a burst"),
                () -> assertEquals(Arrays.asList(3, 3), host.reportedUses));
    }

    @Test
    void hostReportsOnlyTheOperationsActuallyUsed() {
        host.grant = 100;
        cpu.prepare(pattern, 5);

        tick();

        assertAll(() -> assertEquals(5, medium.pushes), () -> assertEquals(Arrays.asList(5), host.reportedUses));
    }

    @Test
    void noGrantNoDispatch() {
        host.grant = 0;
        cpu.prepare(pattern, 64);

        tick();

        assertEquals(0, medium.pushes);
    }

    @Test
    void inactiveHostDoesNotDispatch() {
        host.grant = 10;
        cpu.active = false;
        cpu.prepare(pattern, 64);

        tick();

        assertEquals(0, medium.pushes);
    }

    @Test
    void jobChangesMarkTheHostDirty() {
        host.grant = 10;
        cpu.prepare(pattern, 64);

        tick();

        assertEquals(1, host.dirtyNotifications);
    }

    @Test
    void capacitiesAreSetByTheHost() {
        cpu.setAvailableStorage(4096);
        cpu.setCoProcessors(7);

        assertAll(() -> assertEquals(4096, cpu.getAvailableStorage()), () -> assertEquals(7, cpu.getCoProcessors()));
    }

    @Test
    void theNetworkFindsTheHostsCPUs() {
        cache.onUpdateTick();

        assertTrue(cache.hasCpu(cpu));
    }

    @Test
    void destroyedCPUsAreDropped() {
        cache.onUpdateTick();
        cpu.destroy();
        cache.onUpdateTick();

        assertFalse(cache.hasCpu(cpu));
    }

    @Test
    void cpuIsNamedByItsHost() {
        host.name = "Clerk Bartleby";

        cpu.updateName();

        assertEquals("Clerk Bartleby", cpu.getName());
    }

    @Test
    void dispatchFiguresCoverTheLastSecond() {
        host.grant = 1;
        cpu.prepare(pattern, 64);

        for (int i = 0; i < 20; i++) {
            tick();
        }

        assertAll(
                () -> assertEquals(20, cpu.getDispatchRate()),
                () -> assertEquals(20 + 44, cpu.getDispatchDemand(), "The 44 crafts left were all ready"));
    }

    @Test
    void demandIsTheRateWhenDispatchIsNotTheLimit() {
        host.grant = 1;
        cpu.prepare(pattern, 64);
        cpu.extractAllIngredients();

        for (int i = 0; i < 20; i++) {
            tick();
        }

        assertAll(() -> assertEquals(0, cpu.getDispatchRate()), () -> assertEquals(0, cpu.getDispatchDemand()));
    }

    private void tick() {
        cpu.updateCraftingLogic(grid, energy, cache);
    }

    private static ICraftingPatternDetails processingPattern() {
        final ItemStack encoded = AEApi.instance().definitions().items().encodedPattern().maybeStack(1).get();
        final NBTTagCompound tag = new NBTTagCompound();
        final NBTTagList inputs = new NBTTagList();
        inputs.appendTag(new ItemStack(Blocks.cobblestone, 1).writeToNBT(new NBTTagCompound()));
        final NBTTagList outputs = new NBTTagList();
        outputs.appendTag(new ItemStack(Blocks.stone, 1).writeToNBT(new NBTTagCompound()));
        tag.setTag("in", inputs);
        tag.setTag("out", outputs);
        encoded.setTagCompound(tag);
        return new PatternHelper(encoded, null);
    }

    private static final class TestHost implements ICraftingCPUHost {

        private final List<HostedCraftingCPUCluster> cpus = new ArrayList<>();
        private final List<Integer> reportedUses = new ArrayList<>();
        private IGridNode node;
        private int grant;
        private int dirtyNotifications;
        private String name;

        @Override
        public Collection<? extends HostedCraftingCPUCluster> getHostedCPUs() {
            return this.cpus;
        }

        @Override
        public World getHostWorld() {
            return null;
        }

        @Override
        public WorldCoord getHostLocation() {
            return new WorldCoord(0, 0, 0);
        }

        @Override
        public int grantOperations(HostedCraftingCPUCluster cpu) {
            return this.grant;
        }

        @Override
        public void operationsUsed(HostedCraftingCPUCluster cpu, int used) {
            this.reportedUses.add(used);
        }

        @Override
        public void markHostDirty() {
            this.dirtyNotifications++;
        }

        @Override
        public String getHostedCPUName(HostedCraftingCPUCluster cpu) {
            return this.name;
        }

        @Override
        public IGridNode getActionableNode() {
            return this.node;
        }

        @Override
        public IGridNode getGridNode(ForgeDirection dir) {
            return this.node;
        }

        @Override
        public AECableType getCableConnectionType(ForgeDirection dir) {
            return AECableType.GLASS;
        }

        @Override
        public void securityBreak() {}
    }

    private static final class HostBlock extends MockGridBlock {

        private final TestHost host;

        private HostBlock(TestHost host) {
            this.host = host;
        }

        @Override
        public IGridHost getMachine() {
            return this.host;
        }
    }

    /// The mock grid is unpowered, so activity is set by the test.
    private static final class TestCPU extends HostedCraftingCPUCluster {

        private boolean active = true;

        private TestCPU(ICraftingCPUHost host) {
            super(host);
        }

        private void prepare(ICraftingPatternDetails pattern, int crafts) {
            isComplete = false;
            tasks.put(pattern, new Progress(crafts));
            inventory.injectItems(
                    AEItemStack.create(new ItemStack(Blocks.cobblestone)).setStackSize(crafts),
                    Actionable.MODULATE);
        }

        private void extractAllIngredients() {
            inventory.extractItems(
                    AEItemStack.create(new ItemStack(Blocks.cobblestone)).setStackSize(Long.MAX_VALUE),
                    Actionable.MODULATE);
        }

        @Override
        public boolean isActive() {
            return this.active && !this.isDestroyed();
        }
    }

    private static final class Progress extends CraftingCPUCluster.TaskProgress {

        private Progress(long crafts) {
            value = crafts;
        }
    }

    private static final class AcceptingMedium implements ICraftingMedium {

        private int pushes;

        @Override
        public boolean pushPattern(ICraftingPatternDetails details, InventoryCrafting table) {
            for (int slot = 0; slot < table.getSizeInventory(); slot++) {
                final var input = ((MEInventoryCrafting) table).getAEStackInSlot(slot);
                if (input != null) input.setStackSize(0);
            }
            pushes++;
            return true;
        }

        @Override
        public boolean isBusy() {
            return false;
        }
    }
}
