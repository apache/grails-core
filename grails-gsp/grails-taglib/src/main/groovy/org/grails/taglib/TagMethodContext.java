/*
 *  Licensed to the Apache Software Foundation (ASF) under one
 *  or more contributor license agreements.  See the NOTICE file
 *  distributed with this work for additional information
 *  regarding copyright ownership.  The ASF licenses this file
 *  to you under the Apache License, Version 2.0 (the
 *  "License"); you may not use this file except in compliance
 *  with the License.  You may obtain a copy of the License at
 *
 *    https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing,
 *  software distributed under the License is distributed on an
 *  "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 *  KIND, either express or implied.  See the License for the
 *  specific language governing permissions and limitations
 *  under the License.
 */
package org.grails.taglib;

import java.util.Map;

import groovy.lang.Closure;

public final class TagMethodContext {

    private static final int ATTRS = 0;
    private static final int BODY = 1;
    private static final int PARENT = 2;
    private static final Object ROOT = new Object();

    // Reuse the outer frame across sibling calls. Only a cleared JDK array survives
    // a request, so a pooled thread cannot retain a tag library or its class loader.
    private static final ThreadLocal<Object[]> CURRENT = ThreadLocal.withInitial(() -> new Object[3]);

    private TagMethodContext() {
    }

    public static void push(Map<?, ?> attrs, Closure<?> body) {
        Object[] frame = CURRENT.get();
        if (frame[PARENT] == null) {
            frame[ATTRS] = attrs;
            frame[BODY] = body;
            frame[PARENT] = ROOT;
        } else {
            CURRENT.set(new Object[] {attrs, body, frame});
        }
    }

    public static void pop() {
        Object[] frame = CURRENT.get();
        if (frame[PARENT] instanceof Object[] parent) {
            CURRENT.set(parent);
        } else {
            frame[ATTRS] = null;
            frame[BODY] = null;
            frame[PARENT] = null;
        }
    }

    public static Map<?, ?> currentAttrs() {
        return (Map<?, ?>) CURRENT.get()[ATTRS];
    }

    public static Closure<?> currentBody() {
        return (Closure<?>) CURRENT.get()[BODY];
    }
}
