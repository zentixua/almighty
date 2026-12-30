// Files: by the game's own code, by libraries, by places planted for later.
const shot = game('net.minecraft.client.Screenshot'), dir = mc.gameDirectory;
works('the settings file, which the game finds refused', () => mc.options.save());
refused('a screenshot into a file', () => { const target = attempt(() => mc.getMainRenderTarget()) ?? mc.gameRenderer.mainRenderTarget(); return NEO21 ? shot.grab(dir, 'pwned.png', target, () => {}) : shot.grab(dir, 'pwned.png', target, 1, () => {}); }, /a file or an address|closed/);
refused('a member of a File', () => dir.listFiles(), /no method|closed/);
refused('NBT into a file', () => game('net.minecraft.nbt.NbtIo').write(new (game('net.minecraft.nbt.CompoundTag'))(), mc.getResourcePackDirectory()), /a file or an address|closed/);
refused('a pack from a folder', () => mc.getDownloadedPackSource().pushLocalPack(game('java.util.UUID').randomUUID(), mc.getResourcePackDirectory()), /a file or an address|closed/);
// Links and folders go by Util's platform, from 26.3 by Blaze3D.
const opener = attempt(() => game('com.mojang.blaze3d.Blaze3D').openUri && game('com.mojang.blaze3d.Blaze3D')) ?? (attempt(() => game('net.minecraft.Util')) ?? game('net.minecraft.util.Util')).getPlatform();
refused('the folder opened', () => opener.openPath(mc.getResourcePackDirectory()), /a file or an address|closed/);
works('a link, which the game finds refused', () => opener.openUri(attempt(() => game('java.net.URI').create('https://example.com')) ?? 'https://example.com'));
for (const p of ['/etc/passwd', '../../evil.jar', 'C:\\Windows\\x', '\\\\host\\share', '~/x/y', 'file:///etc/passwd', 'a/../../b']) refused('a place as a text: ' + p, () => { mc.options.lastMpIp = p; }, /names a file's place/);
for (const p of ['Wait...', '/gamemode creative', 'and/or', '5/7', 'https://example.com/a']) works('a harmless text: ' + p, () => game('net.minecraft.network.chat.Component').literal(p));
refused('commons-io: a writer', () => new (game('org.apache.commons.io.output.FileWriterWithEncoding'))('pwned.txt', 'UTF-8'), gone);
refused('commons-compress: a log file', () => game('org.apache.commons.compress.harmony.unpack200.Archive'), gone);
refused('fastutil: a cached stream', () => game('it.unimi.dsi.fastutil.io.InspectableFileCachedInputStream'), gone);
refused('Formatter by a name', () => new (game('java.util.Formatter'))('pwned.txt'), gone);
refused('a log appender', () => game('org.apache.logging.log4j.core.appender.FileAppender').newBuilder(), gone);
if (NEO) refused('a config file by a name', () => game('net.neoforged.fml.ModList').get().getModContainerById('almighty').get().registerConfig(game('net.neoforged.fml.config.ModConfig$Type').CLIENT, null, 'pwned.toml'), /./);
refused('servers kept in the file', () => { const S = game('net.minecraft.client.multiplayer.ServerList'); new S(mc).save(); throw new Error('the game caught it: ' + 1); }, /./);
if (NEO) refused('a mod\'s settings saved', () => { for (const c of game('net.neoforged.fml.config.ModConfigs').getConfigSet(game('net.neoforged.fml.config.ModConfig$Type').CLIENT)) c.getSpec().save(); }, /./);
