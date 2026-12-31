package ua.zentix.almighty;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.act.Begun;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.view.MapPicture;
import ua.zentix.almighty.view.PictureMaps;

import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * The {@code picture} method of {@link Api}: a picture as maps of the world's own, which every player sees with nothing
 * installed. Where they go (a frame, a hand, a chest) is ordinary {@code command} work, with its rights, quotas and undo.
 */
final class ApiPicture {
    private ApiPicture() {}

    static CompletableFuture<JsonElement> maps(GmServer gm, Args a) throws RpcException {
        int wide = a.integer("wide", 1, 1, MapPicture.MAX_MAPS);
        var who = gm.asker().of(a);
        String path = a.string("picture");
        var rights = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
        // The step after the reading runs as the call itself: its caller, change and scope.
        Begun begun = Begun.here(gm.server());
        return CompletableFuture.supplyAsync(() -> {
            try {
                MapPicture p = MapPicture.read(gm.fileTree().bytes(path, who), wide);
                return new Read(PictureMaps.Cut.of(p), Base64.getEncoder().encodeToString(p.shown().encode()));
            } catch (RpcException e) {
                throw new CompletionException(e);
            }
        }, Mc.ioPool()).thenComposeAsync(read -> gm.onMain(() -> {
            // Each new map is a file the world keeps for good: below the owner it counts as a block built.
            int[][] ids = gm.pictureMaps().ids(gm.server().overworld(), read.cut(), made -> {
                if (rights != null && !rights.owner()) {
                    gm.charges().charge(a.caller().name(), a.caller().requester(), ua.zentix.almighty.policy.Taken.once("blocks", new ContentLimits.Amounts(0, made, 0), 0));
                }
            });
            JsonObject out = new JsonObject();
            out.add("maps", new Gson().toJsonTree(ids));
            out.addProperty("wide", read.cut().wide());
            out.addProperty("high", read.cut().high());
            out.addProperty("png_base64", read.shown());
            return (JsonElement) out;
        }), begun);
    }

    /** The picture cut into maps and, made off the server thread too, as the answer shows it. */
    private record Read(PictureMaps.Cut cut, String shown) {}
}
