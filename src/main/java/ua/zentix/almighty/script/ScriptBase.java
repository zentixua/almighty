package ua.zentix.almighty.script;

import groovy.lang.Binding;
import groovy.lang.Script;
import org.codehaus.groovy.runtime.ResourceGroovyMethods;

import java.io.File;
import java.io.IOException;

/**
 * The class every script extends: text it compiles while it runs is compiled as the script itself was. Groovy's own
 * {@link Script#evaluate} makes a shell with default settings, so what it ran had no guard, stop check or imports.
 */
public abstract class ScriptBase extends Script {
    /** What this script was compiled to ({@link Scripts#create} sets it). */
    private Scripts.Compiled own;

    protected ScriptBase() {}

    protected ScriptBase(Binding binding) {
        super(binding);
    }

    final void compiled(Scripts.Compiled c) {
        own = c;
    }

    @Override
    public Object evaluate(String text) {
        return Scripts.evaluate(own, text, getBinding());
    }

    @Override
    public Object evaluate(File file) throws IOException {
        return evaluate(ResourceGroovyMethods.getText(file));
    }

    @Override
    public void run(File file, String[] arguments) throws IOException {
        getBinding().setVariable("args", arguments);
        evaluate(file);
    }
}
