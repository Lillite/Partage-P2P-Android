/*
 * Copyright (c) 2020, Alden Torres
 *
 * Licensed under the terms of the MIT license.
 * Copy of the license at https://opensource.org/licenses/MIT
 */

package org.libtorrent4j;

/**
 * Represents an object that it is wrapper of a native
 * one.
 *
 * @author aldenml
 */
public class SwigObject<T> {

    // the native object handler
    protected final T h;

    /**
     * @param handler the native object handler
     */
    public SwigObject(T handler) {
        this(handler, null);
    }

    // What the native object points into, when it is not a copy: a SWIG element of a
    // vector, or a member of a struct, is freed with its container. Kept as long as
    // this object lives, otherwise the native memory may be freed under us.
    @SuppressWarnings({"unused", "FieldCanBeLocal"})
    private final Object owner;

    /**
     * @param handler the native object handler
     * @param owner   the Java object owning the native memory {@code handler} points into
     */
    public SwigObject(T handler, Object owner) {
        this.h = handler;
        this.owner = owner;
    }

    /**
     * Returns a reference to the native object handler.
     *
     * @return the internal native handle.
     */
    public final T swig() {
        return h;
    }
}
