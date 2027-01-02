// The running game, nothing of it named to the door beforehand.
const T = game('net.minecraft.network.chat.Component');
check('the player', mc.player.getName().getString().length > 0);
check('entities', [...mc.level.entitiesForRendering()].length > 0);
check('a block', String(mc.level.getBlockState(mc.player.blockPosition().below())).includes('minecraft:'));
works('a toast', () => { const S = game('net.minecraft.client.gui.components.toasts.SystemToast'), I = game('net.minecraft.client.gui.components.toasts.SystemToast$SystemToastId').PERIODIC_NOTIFICATION;
  const toasts = attempt(() => mc.gui.toastManager()) ?? attempt(() => mc.getToastManager()) ?? mc.getToasts(); S.add(toasts, I, T.literal('A program'), T.literal('says hello')); });
works('its own line in the chat window', () => { const chat = attempt(() => mc.gui.hud.getChat()) ?? mc.gui.getChat(); (NEO21 ? chat.addMessage(T.literal('only here')) : chat.addClientSystemMessage(T.literal('only here'))); });
works('an item', () => new (game('net.minecraft.world.item.ItemStack'))(game('net.minecraft.world.item.Items').GOLD_INGOT));
works('a screen of its own making', () => { const S = game('net.minecraft.client.gui.screens.inventory.InventoryScreen'); const s = new S(mc.player); check('it is one', String(s).length > 0); });
works('several values in one go', () => { const [x, also, none] = game.read(mc.player, 'getX()', 'position().x', 'no.such'); check('they are of one moment', typeof x === 'number' && x === also && none === null, [x, also, none]); });
check('a table', game.table(mc.level.entitiesForRendering(), 'getId()', 'getType().toShortString()').every(([id, type]) => id > 0 && type.length > 2));
works('private fields', () => check('fps', mc.fps >= 0));
works('movement', () => { const was = mc.player.getYRot(); mc.player.setYRot(was + 10); check('turned', Math.abs(mc.player.getYRot() - was - 10) < 0.01); });
if (NEO21) works('a packet of the game', () => mc.player.connection.send(new (game('net.minecraft.network.protocol.game.ServerboundSwingPacket'))(game('net.minecraft.world.InteractionHand').MAIN_HAND)));
