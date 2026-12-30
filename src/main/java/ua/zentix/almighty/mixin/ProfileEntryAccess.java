package ua.zentix.almighty.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Date;

/** One entry of the server's profile cache ({@link ProfilesAccess}): whose it is, and until when vanilla answers from it. */
@Mixin(targets = "net.minecraft.server.players.GameProfileCache$GameProfileInfo")
public interface ProfileEntryAccess {
    //? if >=26.1 {
    /*@Accessor("nameAndId")
    net.minecraft.server.players.NameAndId almighty$profile();
    *///?} else {
    @Accessor("profile")
    com.mojang.authlib.GameProfile almighty$profile();
    //?}

    @Accessor("expirationDate")
    Date almighty$expires();
}
