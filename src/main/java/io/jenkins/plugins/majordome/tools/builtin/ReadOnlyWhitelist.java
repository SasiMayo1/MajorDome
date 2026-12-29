package io.jenkins.plugins.majordome.tools.builtin;

import hudson.model.Cause;
import hudson.model.Computer;
import hudson.model.Executor;
import hudson.model.Item;
import hudson.model.Label;
import hudson.model.Node;
import hudson.model.Queue;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.View;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Set;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.scriptsecurity.sandbox.Whitelist;

/**
 * What a read-only script may call on Jenkins objects, on top of the basic Groovy and JDK methods of Script
 * Security's generic list: getters of jobs, builds, nodes, the queue and views, and nothing that reads
 * secrets, files, logs, environment or configuration, or that changes anything. Getters take no arguments,
 * except a few lookups by name or number. The script runs as the user, so Jenkins hides what they may not read.
 */
final class ReadOnlyWhitelist extends Whitelist {

    private static final Set<Class<?>> RECEIVERS = Set.of(Jenkins.class, Item.class, Run.class, Computer.class,
            Node.class, Queue.class, Queue.Item.class, Result.class, Label.class, Executor.class, Cause.class,
            View.class);

    /** Getter names that read something sensitive or large, or that do more than read. */
    private static final Pattern DENIED = Pattern.compile("(?i).*(secret|credential|password|token|key|log|file|dir"
            + "|path|workspace|env|config|channel|propert|descriptor|acl|auth|security|xml|api|stream|reader|writer"
            + "|lock|future|action|plugin|extension|url|host|crumb|session|user|permission|monitor|clouds?\\b|launcher"
            + "|retention|connect|terminate|instance).*");

    private static final Set<String> LOOKUPS = Set.of("getItemByFullName", "getItem", "getBuildByNumber",
            "getComputer", "getNode", "getLabel", "getView", "isWorseThan", "isBetterThan", "isWorseOrEqualTo",
            "isBetterOrEqualTo", "allItems", "getAllItems");

    static boolean receiverAllowed(Object receiver) {
        for (Class<?> c : RECEIVERS) {
            if (c.isInstance(receiver)) {
                return true;
            }
        }
        return false;
    }

    static boolean getterAllowed(Method method) {
        String name = method.getName();
        if (Set.of("toString", "equals", "hashCode", "compareTo").contains(name)) {
            return true;
        }
        if (DENIED.matcher(name).matches() && !Set.of("getAllItems", "allItems").contains(name)) {
            return false;
        }
        if (LOOKUPS.contains(name)) {
            for (Class<?> p : method.getParameterTypes()) {
                if (p != String.class && p != int.class && p != Integer.class && p != Class.class && p != Result.class) {
                    return false;
                }
            }
            return true;
        }
        return method.getParameterCount() == 0
                && (name.startsWith("get") || name.startsWith("is") || name.startsWith("has") || name.equals("size"));
    }

    @Override
    public boolean permitsMethod(Method method, Object receiver, Object[] args) {
        if (receiver instanceof groovy.lang.Script) {
            return Set.of("println", "print", "printf").contains(method.getName());
        }
        return receiverAllowed(receiver) && getterAllowed(method);
    }

    @Override
    public boolean permitsConstructor(Constructor<?> constructor, Object[] args) {
        // What groovy.transform.TimedInterrupt throws when the time is up.
        return constructor.getDeclaringClass() == java.util.concurrent.TimeoutException.class;
    }

    @Override
    public boolean permitsStaticMethod(Method method, Object[] args) {
        Class<?> c = method.getDeclaringClass();
        String name = method.getName();
        if (c == Jenkins.class) {
            return name.equals("get") || name.equals("getInstanceOrNull");
        }
        if (c == org.codehaus.groovy.runtime.DefaultGroovyMethods.class && Set.of("println", "print").contains(name)
                && method.getParameterCount() > 0 && method.getParameterTypes()[0] == groovy.lang.Closure.class) {
            return true; // println inside a closure: printed by the script, into its output
        }
        // The checks groovy.transform.TimedInterrupt adds to loops.
        return c == System.class && name.equals("nanoTime") || c == Thread.class && name.equals("currentThread");
    }

    @Override
    public boolean permitsFieldGet(Field field, Object receiver) {
        return false;
    }

    @Override
    public boolean permitsFieldSet(Field field, Object receiver, Object value) {
        return false;
    }

    @Override
    public boolean permitsStaticFieldGet(Field field) {
        // Result.SUCCESS, Result.FAILURE…
        return field.getDeclaringClass() == Result.class && Modifier.isFinal(field.getModifiers());
    }

    @Override
    public boolean permitsStaticFieldSet(Field field, Object value) {
        return false;
    }
}
