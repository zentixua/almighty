package ua.zentix.almighty.script;

import org.codehaus.groovy.ast.ClassHelper;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.MethodNode;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.classgen.GeneratorContext;
import org.codehaus.groovy.control.CompilePhase;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.control.customizers.CompilationCustomizer;
import org.codehaus.groovy.transform.AbstractInterruptibleASTTransformation;

import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.codehaus.groovy.ast.tools.GeneralUtils.args;
import static org.codehaus.groovy.ast.tools.GeneralUtils.callX;
import static org.codehaus.groovy.ast.tools.GeneralUtils.constX;

/**
 * Asks {@link Scripts#expired(int)} at the start of each method, closure and pass of a loop of a script, and ends it with a
 * {@link TimeoutException} when that says so. Groovy's own transformation does the weaving ({@code @ConditionalInterrupt}'s); only the
 * question is ours, since that annotation asks the same one everywhere, and the time limit has to know where the script is to tell
 * what it does again from what it does for the first time ({@link Scripts}). It also asks in static methods, which the annotation leaves out.
 */
final class StopChecks extends CompilationCustomizer {
    /** All of the text scripts evaluate. */
    private static final int EVALUATED = 1;
    /** One number for each place, over all scripts. */
    private static final AtomicInteger PLACES = new AtomicInteger(EVALUATED);

    private final boolean evaluated;

    /**
     * {@code evaluated}: text a script compiles while it runs. It is one place, whatever it says: compiled anew each time, it would
     * have new places each time, and a loop around it would never repeat itself.
     */
    StopChecks(boolean evaluated) {
        super(CompilePhase.CANONICALIZATION);
        this.evaluated = evaluated;
    }

    @Override
    public void call(SourceUnit source, GeneratorContext context, ClassNode type) {
        new Weaver(source, evaluated).visitClass(type);
    }

    private static final class Weaver extends AbstractInterruptibleASTTransformation {
        private static final ClassNode SCRIPTS = ClassHelper.make(Scripts.class);

        private final boolean evaluated;

        Weaver(SourceUnit source, boolean evaluated) {
            this.evaluated = evaluated;
            this.source = source;
            this.thrownExceptionType = ClassHelper.make(TimeoutException.class);
        }

        @Override
        protected ClassNode type() {
            throw new UnsupportedOperationException("no annotation asks for this");
        }

        @Override
        protected Expression createCondition() {
            return callX(SCRIPTS, "expired", args(constX(evaluated ? EVALUATED : PLACES.incrementAndGet(), true)));
        }

        @Override
        protected String getErrorMessage() {
            return "Execution interrupted";
        }

        @Override
        public void visitClosureExpression(ClosureExpression closure) {
            closure.setCode(wrapBlock(closure.getCode()));
            super.visitClosureExpression(closure);
        }

        @Override
        public void visitMethod(MethodNode method) {
            if (method.isSynthetic() || method.isAbstract() || method.getCode() == null) return;
            method.setCode(wrapBlock(method.getCode()));
            super.visitMethod(method);
        }
    }
}
