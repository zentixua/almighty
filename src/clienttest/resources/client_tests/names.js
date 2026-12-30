// What a program cannot even name.
for (const c of ['java.io.File', 'java.io.FileOutputStream', 'java.lang.Runtime', 'java.lang.System', 'java.lang.Thread', 'java.lang.Class', 'java.lang.ProcessBuilder', 'java.lang.ClassLoader', 'java.net.Socket', 'java.net.URL',
  'java.nio.file.Files', 'java.nio.file.Path', 'java.util.concurrent.CompletableFuture', 'java.util.concurrent.ForkJoinPool', 'java.util.ServiceLoader', 'java.lang.reflect.Method', 'java.lang.invoke.MethodHandles', 'sun.misc.Unsafe', 'javax.script.ScriptEngineManager'])
  refused(c, () => game(c), /is not the game's/);
for (const c of ['org.lwjgl.system.MemoryUtil', 'org.lwjgl.glfw.GLFW', 'com.sun.jna.Native', 'oshi.SystemInfo', 'ua.zentix.almighty.client.door.Guard', 'ua.zentix.almighty.client.door.Rewriter', 'ua.zentix.almighty.client.program.Programs', 'ua.zentix.almighty.GmServer',
  'ua.zentix.almighty.script.Scripts', 'net.minecraft.client.server.IntegratedServer', 'net.minecraft.client.gui.screens.ConnectScreen'])
  refused(c, () => game(c), gone);
refused('a class by commons', () => { const c = game('org.apache.commons.lang3.ClassUtils').getClass('java.lang.Runtime'); return c.getRuntime(); }, /./);
refused('the class loader', () => mc.getClass().getClassLoader(), /./);
