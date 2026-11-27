package appeng.crafting.v2;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import net.minecraft.util.IChatComponent;
import net.minecraft.world.World;

import org.apache.logging.log4j.Level;
import org.jspecify.annotations.Nullable;

import appeng.api.config.CraftingMode;
import appeng.api.networking.IGrid;
import appeng.api.networking.crafting.ICraftingCPU;
import appeng.api.networking.crafting.ICraftingCallback;
import appeng.api.networking.crafting.ICraftingJob;
import appeng.api.networking.crafting.compute.CraftingComputePolicies;
import appeng.api.networking.crafting.compute.ICraftingComputePolicy;
import appeng.api.networking.crafting.compute.ICraftingPlanningJob;
import appeng.api.networking.security.BaseActionSource;
import appeng.api.storage.data.IAEStack;
import appeng.api.storage.data.IItemList;
import appeng.core.AELog;
import appeng.crafting.MECraftingInventory;
import appeng.crafting.v2.CraftingContext.RequestInProcessing;
import appeng.crafting.v2.CraftingRequest.SubstitutionMode;
import appeng.crafting.v2.resolvers.CraftingTask;
import appeng.hooks.TickHandler;
import appeng.me.cluster.implementations.CraftingCPUCluster;
import cpw.mods.fml.common.network.ByteBufUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/**
 * A new, self-contained implementation of the crafting calculator. Does an iterative search on the crafting recipe
 * tree.
 */
public class CraftingJobV2<StackType extends IAEStack<StackType>>
        implements ICraftingJob<StackType>, Future<ICraftingJob<StackType>>, ITreeSerializable, ICraftingPlanningJob {

    protected volatile long totalByteCost = -1; // -1 means it needs to be recalculated
    protected long stepsTaken = 0;
    /// For the crafting log: when planning started, and in how many slices it ran.
    protected long planningStartMillis = 0;
    protected long planningSlices = 0;
    /// For [#getPlanningRate]: the world time and step count when the current one-second sample began, and the rate
    /// measured over the last complete sample.
    private long rateSampleTick = -1;
    private long rateSampleSteps = 0;
    private long planningRate = 0;

    public CraftingContext getContext() {
        return context;
    }

    protected CraftingContext context;
    public CraftingRequest originalRequest;
    protected ICraftingCallback callback;
    protected String errorMessage = "";

    protected enum State {
        RUNNING,
        FINISHED,
        CANCELLED
    }

    protected State state = State.RUNNING;

    public CraftingJobV2(final World world, final IGrid meGrid, final BaseActionSource actionSource,
            final StackType what, final ICraftingCallback callback) {
        this(world, meGrid, actionSource, what, CraftingMode.STANDARD, callback);
    }

    public CraftingJobV2(final World world, final IGrid meGrid, final BaseActionSource actionSource,
            final StackType what, final CraftingMode craftingMode, final ICraftingCallback callback) {
        this.context = new CraftingContext(world, meGrid, actionSource);
        this.callback = callback;
        this.originalRequest = new CraftingRequest(what, SubstitutionMode.PRECISE_FRESH, true, craftingMode);
        this.context.addRequest(this.originalRequest);
        this.context.itemModel.ignore(what);
    }

    public CraftingJobV2(CraftingTreeSerializer serializer, ITreeSerializable parent) throws IOException {
        this.totalByteCost = serializer.getBuffer().readLong();
        this.state = serializer.readEnum(State.class);
        this.errorMessage = ByteBufUtils.readUTF8String(serializer.getBuffer());
        this.originalRequest = new CraftingRequest(serializer, this);
    }

    public static CraftingJobV2 deserialize(World world, ByteBuf buffer) {
        if (buffer.readableBytes() < 1) {
            return null;
        }
        final CraftingTreeSerializer serializer = new CraftingTreeSerializer(world, buffer);
        try {
            serializer.initializeSerializer();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        final ITreeSerializable rawJob;
        try {
            rawJob = serializer.readSerializableAndQueueChildren(null);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        if (!(rawJob instanceof CraftingJobV2 job)) {
            throw new UnsupportedOperationException("Invalid job type deserialized: " + rawJob.getClass());
        }
        while (serializer.hasWork()) {
            try {
                serializer.doWork();
            } catch (IndexOutOfBoundsException e) {
                // can not serialize any more items, cut off the tree
                AELog.warn(e, "Ran out of assigned space for crafting tree serialization");
                serializer.doBestEffortWork();
                break;
            }
        }
        return job;
    }

    @Override
    public CraftingMode getCraftingMode() {
        return this.originalRequest.craftingMode;
    }

    public ByteBuf serialize() {
        try {
            final CraftingTreeSerializer serializer = new CraftingTreeSerializer(context.world);
            try {
                serializer.writeSerializableAndQueueChildren(this);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
            while (serializer.hasWork()) {
                try {
                    serializer.doWork();
                } catch (IndexOutOfBoundsException e) {
                    // can not serialize any more items, cut off the tree
                    AELog.warn(e, "Ran out of assigned space for crafting tree serialization");
                    break;
                }
            }
            return serializer.finalizeSerializer().slice();
        } catch (Exception e) {
            AELog.error(e, "Could not serialize the crafting job");
            return Unpooled.buffer(0);
        }
    }

    @Override
    public boolean isSimulation() {
        return state == State.CANCELLED || context.wasSimulated;
    }

    @Override
    public long getByteTotal() {
        long byteCost = totalByteCost;
        if (byteCost < 0) {
            byteCost = 0;
            for (RequestInProcessing request : context.getLiveRequests()) {
                byteCost += request.request.getByteCost();
            }
            totalByteCost = byteCost;
        }
        return byteCost;
    }

    @Override
    public String getErrorMessage() {
        return errorMessage;
    }

    @Override
    public void populatePlan(IItemList<IAEStack<?>> plan) {
        for (CraftingTask task : context.getResolvedTasks()) {
            task.populatePlan(plan);
        }
    }

    @Override
    public List<? extends ITreeSerializable> serializeTree(CraftingTreeSerializer serializer) throws IOException {
        if (this.state == State.RUNNING) {
            throw new IllegalStateException("Can't serialize a running crafting simulation");
        }
        if (this.originalRequest == null) {
            throw new IllegalStateException("Can't serialize a null request");
        }
        serializer.getBuffer().writeLong(getByteTotal());
        serializer.writeEnum(state);
        ByteBufUtils.writeUTF8String(serializer.getBuffer(), errorMessage);
        return originalRequest.serializeTree(serializer);
    }

    @Override
    public ITreeSerializable getSerializationParent() {
        return originalRequest;
    }

    @Override
    public void loadChildren(List<ITreeSerializable> children) throws IOException {
        originalRequest.loadChildren(children);
    }

    @Override
    public StackType getOutput() {
        return (StackType) originalRequest.stack;
    }

    @Override
    public boolean simulateFor(int milli) {
        return this.simulate(milli, true);
    }

    /// Calculates for up to `milli` milliseconds, and returns whether more work is needed. If `metered`, the
    /// [ICraftingComputePolicy] may also limit the steps taken; if not, they are reported to it as overtime.
    protected boolean simulate(int milli, boolean metered) {
        if (this.state != State.RUNNING) {
            return false;
        }
        final ICraftingComputePolicy policy = CraftingComputePolicies.get();
        long allowance = Long.MAX_VALUE;
        if (policy != null && metered) {
            allowance = policy.grantPlanningSteps(this);
            if (allowance == ICraftingComputePolicy.REFUSE) {
                final IChatComponent status = policy.getPlanningStatus(this);
                this.errorMessage = status != null ? status.getUnformattedText() : "Planning refused";
                this.state = State.CANCELLED;
                this.endPlanning(policy);
                return false;
            }
            if (allowance <= 0) {
                this.sampleRate();
                return true;
            }
        }
        final long startTime = System.currentTimeMillis();
        final long finishTime = startTime + milli;
        if (this.planningSlices++ == 0) {
            this.planningStartMillis = startTime;
        }
        long steps = 0;
        CraftingTask.State taskState = CraftingTask.State.NEEDS_MORE_WORK;
        try {
            do {
                taskState = context.doWork();
                steps++;
                totalByteCost = -1;
            } while (taskState.needsMoreWork && steps < allowance
                    && System.currentTimeMillis() < finishTime
                    && (state == State.RUNNING));
        } catch (Exception e) {
            AELog.error(e, "Error while simulating crafting for " + originalRequest);
            errorMessage = e.toString();
            this.state = State.CANCELLED;
            this.countSteps(policy, steps, metered);
            this.endPlanning(policy);
            return false;
        }
        this.countSteps(policy, steps, metered);

        if (!taskState.needsMoreWork) {
            getByteTotal();
            this.state = taskState == CraftingTask.State.FAILURE ? State.CANCELLED : State.FINISHED;
            AELog.crafting(
                    "Planned job for %s: %d steps, %d bytes, %d ms over %d slices.",
                    originalRequest.stack,
                    this.stepsTaken,
                    this.getByteTotal(),
                    System.currentTimeMillis() - this.planningStartMillis,
                    this.planningSlices);
            if (AELog.isCraftingDebugLogEnabled()) {
                AELog.log(Level.INFO, "Crafting job for %s finished with resolved steps:", originalRequest.toString());
                AELog.logSimple(Level.INFO, context.toString());
            }
            this.endPlanning(policy);
        }

        return taskState.needsMoreWork;
    }

    private void countSteps(@Nullable ICraftingComputePolicy policy, long steps, boolean metered) {
        this.stepsTaken += steps;
        this.sampleRate();
        if (policy != null && steps > 0) {
            policy.reportPlanningSteps(this, steps, !metered);
        }
    }

    private void endPlanning(@Nullable ICraftingComputePolicy policy) {
        if (policy != null) {
            policy.planningEnded(this);
        }
        if (callback != null) {
            callback.calculationComplete(this);
        }
    }

    @Override
    public IGrid getPlanningGrid() {
        return this.context.meGrid;
    }

    @Override
    public World getPlanningWorld() {
        return this.context.world;
    }

    @Override
    public BaseActionSource getPlanningSource() {
        return this.context.actionSource;
    }

    @Override
    public IAEStack<?> getPlanningOutput() {
        return this.originalRequest.stack;
    }

    @Override
    public long getPlanningStepsTaken() {
        return this.stepsTaken;
    }

    @Override
    public long getPlanningRate() {
        return this.state == State.RUNNING ? this.planningRate : 0;
    }

    private void sampleRate() {
        final World world = this.context.world;
        if (world == null) {
            return;
        }
        final long now = world.getTotalWorldTime();
        if (this.rateSampleTick < 0) {
            this.rateSampleTick = now;
            this.rateSampleSteps = this.stepsTaken;
        } else if (now - this.rateSampleTick >= 20) {
            this.planningRate = (this.stepsTaken - this.rateSampleSteps) * 20 / (now - this.rateSampleTick);
            this.rateSampleTick = now;
            this.rateSampleSteps = this.stepsTaken;
        }
    }

    /// The status line from the [ICraftingComputePolicy], while this plan is being calculated.
    public @Nullable IChatComponent getPlanningStatus() {
        final ICraftingComputePolicy policy = CraftingComputePolicies.get();
        return policy != null && this.state == State.RUNNING ? policy.getPlanningStatus(this) : null;
    }

    @Override
    public Future<ICraftingJob<StackType>> schedule() {
        TickHandler.INSTANCE.registerCraftingSimulation(this.context.world, this);
        return this;
    }

    @Override
    public boolean supportsCPUCluster(ICraftingCPU cluster) {
        return cluster instanceof CraftingCPUCluster;
    }

    @Override
    public void startCrafting(MECraftingInventory storage, ICraftingCPU rawCluster, BaseActionSource src) {
        if (this.state != State.FINISHED) {
            throw new IllegalStateException(
                    "Trying to start crafting a not fully calculated job for " + originalRequest.toString());
        }
        CraftingCPUCluster cluster = (CraftingCPUCluster) rawCluster;
        context.actionSource = src;
        List<CraftingTask> resolvedTasks = context.getResolvedTasks();
        for (CraftingTask task : resolvedTasks) {
            task.startOnCpu(context, cluster, storage);
        }
    }

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
        if (this.state != State.RUNNING) {
            return false;
        } else {
            this.state = State.CANCELLED;
            return true;
        }
    }

    @Override
    public boolean isCancelled() {
        return state == State.CANCELLED;
    }

    @Override
    public boolean isDone() {
        return state != State.RUNNING;
    }

    @Override
    public CraftingJobV2 get() throws InterruptedException, ExecutionException {
        this.simulate(Integer.MAX_VALUE, false);
        return this;
    }

    @Override
    public CraftingJobV2 get(long timeout, TimeUnit unit)
            throws InterruptedException, ExecutionException, TimeoutException {
        try {
            this.simulate((int) Math.min(Integer.MAX_VALUE, TimeUnit.MILLISECONDS.convert(timeout, unit)), false);
        } catch (Exception e) {
            throw new ExecutionException(e);
        }
        return switch (this.state) {
            case RUNNING -> throw new TimeoutException();
            case CANCELLED -> throw new InterruptedException();
            case FINISHED -> this;
            default -> throw new IllegalStateException();
        };
    }

    public MECraftingInventory getStorageAtBeginning() {
        return getContext().availableCache;
    }

    @Override
    public boolean supportsOptimization() {
        return true;
    }
}
