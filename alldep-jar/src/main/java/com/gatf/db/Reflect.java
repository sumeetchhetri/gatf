/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.db;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Δ199: calls into a store driver that lives on the <b>project</b> class path (as JDBC drivers do), so GATF neither
 * bundles nor compiles against it. Methods are always looked up on the driver's public API type (an interface or a
 * public class), never on the implementation class, which is often package-private.
 *
 * <p>A driver exception is rethrown as is (unwrapped from {@link InvocationTargetException}); the provider folds it
 * into a masked {@link DbException}.
 */
final class Reflect {

    private Reflect() {
    }

    /** The class, or a {@link DbException} that says which artifact to put on the class path. */
    static Class<?> type(ClassLoader cl, String name, String artifactHint) {
        try {
            return Class.forName(name, true, cl);
        } catch (ClassNotFoundException e) {
            throw new DbException("Driver class " + name + " is not on the project class path; add " + artifactHint
                    + " to it, as you would a JDBC driver");
        } catch (LinkageError e) {
            throw new DbException("Driver class " + name + " is on the class path but a dependency of it is missing ("
                    + e.getClass().getSimpleName() + ": " + e.getMessage() + "); add " + artifactHint + " with its dependencies");
        }
    }

    static Object call(Class<?> api, Object target, String method, Class<?>[] types, Object... args) {
        Method m;
        try {
            m = api.getMethod(method, types);
        } catch (NoSuchMethodException e) {
            throw new DbException("Unsupported driver version: " + api.getName() + "." + method + " not found");
        }
        try {
            return m.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw rethrow(e.getCause());
        } catch (IllegalAccessException e) {
            throw new DbException("Driver method " + api.getName() + "." + method + " is not accessible");
        }
    }

    static Object call(Class<?> api, Object target, String method) {
        return call(api, target, method, new Class<?>[0]);
    }

    static Object construct(Class<?> c, Class<?>[] types, Object... args) {
        Constructor<?> k;
        try {
            k = c.getConstructor(types);
        } catch (NoSuchMethodException e) {
            throw new DbException("Unsupported driver version: no matching " + c.getSimpleName() + " constructor");
        }
        try {
            return k.newInstance(args);
        } catch (InvocationTargetException e) {
            throw rethrow(e.getCause());
        } catch (InstantiationException | IllegalAccessException e) {
            throw new DbException("Driver class " + c.getName() + " cannot be created");
        }
    }

    /** The enum constant {@code name} of {@code enumType}, or a {@link DbException} listing nothing secret. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Object enumValue(Class<?> enumType, String name, String what) {
        try {
            return Enum.valueOf((Class) enumType, name);
        } catch (IllegalArgumentException e) {
            throw new DbException("Unknown " + what + " '" + name + "'");
        }
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException) return (RuntimeException) t;
        if (t instanceof Error) throw (Error) t;
        return new IllegalStateException(t == null ? "driver call failed" : t.getClass().getSimpleName()
                + (t.getMessage() == null ? "" : ": " + DbMask.mask(t.getMessage())));
    }
}
