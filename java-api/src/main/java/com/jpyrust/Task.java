package com.jpyrust;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Names the task a {@link JPyRustBridge#proxy(Class)} interface method calls, when it differs from the method name
 * upper-cased.
 *
 * <pre>{@code
 * interface TextModel {
 *     @Task("SENTIMENT")
 *     double score(String text);
 * }
 * }</pre>
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Task {
    /**
     * The task name, as registered with {@code @task("NAME")} in Python.
     *
     * @return the task name
     */
    String value();
}
