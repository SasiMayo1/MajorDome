package io.jenkins.plugins.majordome.tools.builtin;

import java.util.ArrayList;
import java.util.List;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.MultipleCompilationErrorsException;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.control.messages.SyntaxErrorMessage;

/** Groovy syntax errors, from parsing alone: no class is compiled, no AST transformation runs, nothing runs. */
final class GroovySyntax {

    private GroovySyntax() {}

    static List<String> errors(String script) {
        SourceUnit unit = SourceUnit.create("Script", script);
        List<String> errors = new ArrayList<>();
        try {
            unit.parse();
            unit.completePhase();
            unit.convert();
        } catch (MultipleCompilationErrorsException e) {
            for (Object m : e.getErrorCollector().getErrors()) { // a raw List in this Groovy version
                errors.add(m instanceof SyntaxErrorMessage s ? s.getCause().getMessage() : String.valueOf(m));
            }
        } catch (CompilationFailedException e) {
            errors.add(e.getMessage());
        }
        return errors;
    }
}
