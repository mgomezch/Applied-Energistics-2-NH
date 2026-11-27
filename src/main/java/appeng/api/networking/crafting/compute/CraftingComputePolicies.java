package appeng.api.networking.crafting.compute;

import java.util.Objects;

import org.jspecify.annotations.Nullable;

/// Holds the [ICraftingComputePolicy], if a mod registered one.
public final class CraftingComputePolicies {

    private static @Nullable ICraftingComputePolicy policy;

    private CraftingComputePolicies() {}

    /// Registers `newPolicy`. Call it once, during mod loading.
    ///
    /// @throws IllegalStateException if a policy is already registered
    public static void register(ICraftingComputePolicy newPolicy) {
        Objects.requireNonNull(newPolicy, "newPolicy");
        if (policy != null) {
            throw new IllegalStateException(
                    "A crafting compute policy is already registered: " + policy.getClass().getName());
        }
        policy = newPolicy;
    }

    /// The registered policy, or null.
    public static @Nullable ICraftingComputePolicy get() {
        return policy;
    }

    /// Removes the registered policy, so that tests can set one of their own.
    public static void clear() {
        policy = null;
    }
}
