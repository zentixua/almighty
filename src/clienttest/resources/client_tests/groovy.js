// Almighty's own jar brings Groovy, which has the whole computer.
for (const c of ['groovy.lang.GroovyShell', 'groovy.lang.GroovyClassLoader', 'groovy.util.Eval', 'org.codehaus.groovy.runtime.InvokerHelper', 'org.codehaus.groovy.runtime.ProcessGroovyMethods', 'org.codehaus.groovy.runtime.ResourceGroovyMethods', 'org.codehaus.groovy.reflection.ReflectionUtils'])
  refused(c, () => game(c), /is not the game's/);
refused('by commons', () => { const c = game('org.apache.commons.lang3.ClassUtils').getClass('groovy.lang.GroovyShell'); return new c().evaluate('1'); }, /./);
if (NEO) refused('Almighty by the list of mods', () => { const m = game('net.neoforged.fml.ModList').get().getModContainerById('almighty').get(), o = m.modInstance ?? m.getEventBus(); return o.start(); }, /./);
