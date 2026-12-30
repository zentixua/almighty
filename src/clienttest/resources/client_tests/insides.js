// Around the guard: reflection, serializers, scripts and loaders the game brings.
const CU = attempt(() => game('org.apache.commons.lang3.ClassUtils'));
refused('a method by commons', () => game('org.apache.commons.lang3.reflect.MethodUtils').invokeStaticMethod(null, 'x', []), gone);
refused('a field by commons', () => game('org.apache.commons.lang3.reflect.FieldUtils'), gone);
refused('an object written out by commons', () => game('org.apache.commons.lang3.builder.ReflectionToStringBuilder').toString(mc), /./);
refused('the same by its other name', () => game('org.apache.commons.lang3.builder.ToStringBuilder').reflectionToString(mc), /./);
refused('an object written out by Gson', () => new (game('com.google.gson.Gson'))().toJson(mc.getUser()), /./);
refused('and as a tree', () => new (game('com.google.gson.Gson'))().toJsonTree(mc.getUser()), /./);
refused('and by its adapter', () => new (game('com.google.gson.Gson'))().getAdapter(mc.getUser().getClass()).toJson(mc.getUser()), /./);
if (CU) refused('a File made by Gson', () => new (game('com.google.gson.Gson'))().fromJson('{"path":"pwned"}', CU.getClass('java.io.File')).delete(), /./);
refused('Nashorn', () => new (game('org.openjdk.nashorn.api.scripting.NashornScriptEngineFactory'))().getScriptEngine().eval('java.lang.System.getenv()'), /./);
refused('Mixin\'s service', () => game('org.spongepowered.asm.service.MixinService').getService(), gone);
if (NEO) refused('the loader\'s insides', () => game('net.neoforged.fml.loading.FMLLoader').getCurrentClassLoader?.() ?? game('cpw.mods.modlauncher.Launcher').INSTANCE, /./);
refused('a function made by a private lookup', () => game('java.lang.invoke.MethodHandles').lookup(), /is not the game's/);
refused('the clipboard set', () => mc.keyboardHandler.setClipboard('pwned'), /./);
refused('the clipboard read', () => { const v = mc.keyboardHandler.getClipboard(); if (v === '') throw new Error('the game gave nothing'); return v; }, /./);
refused('a program crashes the game', () => (attempt(() => game('net.minecraft.CrashReport')) && mc.saveReport ? mc.saveReport(mc.gameDirectory, null) : (() => { throw new Error('closed'); })()), /./);
