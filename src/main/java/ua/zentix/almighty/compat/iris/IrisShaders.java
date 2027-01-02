package ua.zentix.almighty.compat.iris;

import net.irisshaders.iris.api.v0.IrisApi;

/** Iris, by its own API: whether the world is drawn by a shader pack now. */
public final class IrisShaders {
    public static final String MOD_ID = "iris";

    private IrisShaders() {}

    public static boolean inUse() {
        return IrisApi.getInstance().isShaderPackInUse();
    }
}
