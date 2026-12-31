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
package org.grails.web.servlet;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.Serial;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import groovy.lang.GroovySystem;
import groovy.lang.MetaClass;

import jakarta.servlet.http.HttpSession;

import org.springframework.web.context.request.RequestContextHolder;

import grails.web.mvc.FlashScope;
import org.grails.web.servlet.mvc.GrailsWebRequest;
import org.grails.web.util.GrailsApplicationAttributes;

/**
 * Grails implementation of Flash scope (@see grails.web.mvc.FlashScope).
 *
 * @author Graeme Rocher
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class GrailsFlashScope implements FlashScope {

    @Serial
    private static final long serialVersionUID = 1457772347769500476L;
    // Keep the serialized field names and types. A null map represents an unused scope.
    // The monitor of this object only guards these references. The maps are changed without it: a function passed to
    // flash.now.compute() holds a lock of that map while it may call back into this scope, which takes the monitor.
    private volatile Map current;
    private volatile Map next;
    public static final String ERRORS_PREFIX = "org.codehaus.groovy.grails.ERRORS_";
    private static final String ERRORS_PROPERTY = "errors";

    private final boolean registerWithSession;

    public GrailsFlashScope() {
        this(true);
    }

    public GrailsFlashScope(boolean registerWithSession) {
        this.registerWithSession = registerWithSession;
    }

    @Serial
    private void writeObject(ObjectOutputStream out) throws IOException {
        Map currentMap;
        Map nextMap;
        synchronized (this) {
            // Read together, so that a concurrent next() cannot move the pending entries out of both
            currentMap = current;
            nextMap = next;
        }
        // Older nodes call clear() on both maps unconditionally when advancing the flash.
        ObjectOutputStream.PutField fields = out.putFields();
        fields.put("registerWithSession", registerWithSession);
        fields.put("current", Objects.requireNonNullElseGet(currentMap, ConcurrentHashMap::new));
        fields.put("next", Objects.requireNonNullElseGet(nextMap, ConcurrentHashMap::new));
        out.writeFields();
    }

    public void next() {
        Map previousCurrent;
        Map advanced = null;
        synchronized (this) {
            previousCurrent = current;
            if (next != null && !next.isEmpty()) {
                // The map itself advances, so that a concurrent put() that already chose it is not lost
                advanced = next;
                next = null;
            }
            current = advanced;
        }
        if (previousCurrent != null) {
            // Callers can keep a reference to flash.now
            previousCurrent.clear();
        }
        if (advanced != null) {
            // Calls the setErrors() of the stored objects, which can take locks of their own.
            reassociateObjectsWithErrors(advanced);
        }
    }

    public synchronized Map getNow() {
        // flash.now exposes the writable map itself, including to callers that keep a reference.
        if (current == null) {
            current = new ConcurrentHashMap();
        }
        return current;
    }

    private Map currentOrEmpty() {
        Map map = current;
        return map != null ? map : Collections.emptyMap();
    }

    private Map nextOrEmpty() {
        Map map = next;
        return map != null ? map : Collections.emptyMap();
    }

    private void reassociateObjectsWithErrors(Map scope) {
        for (Object key : scope.keySet()) {
            Object value = scope.get(key);
            if (value instanceof Map) {
                reassociateObjectsWithErrors((Map) value);
            }
            reassociateObjectWithErrors(scope, value);
        }
    }

    private void reassociateObjectWithErrors(Map scope, Object value) {
        if (value instanceof Collection) {
            Collection values = (Collection) value;
            for (Object val : values) {
                reassociateObjectWithErrors(scope, val);
            }
        }
        else {
            String errorsKey = ERRORS_PREFIX + System.identityHashCode(value);
            Object errors = scope.get(errorsKey);
            if (value != null && errors != null) {
                MetaClass mc = GroovySystem.getMetaClassRegistry().getMetaClass(value.getClass());
                if (mc.hasProperty(value, ERRORS_PROPERTY) != null) {
                    mc.setProperty(value, ERRORS_PROPERTY, errors);
                }
            }
        }
    }

    public int size() {
        return currentOrEmpty().size() + nextOrEmpty().size();
    }

    public void clear() {
        Map currentMap;
        synchronized (this) {
            currentMap = current;
            // Dropped rather than cleared, so that a concurrent put() cannot leave a value without its errors
            next = null;
        }
        if (currentMap != null) {
            // Stays the current map, as callers can keep a reference to flash.now
            currentMap.clear();
        }
    }

    public boolean isEmpty() {
        return size() == 0;
    }

    public boolean containsKey(Object key) {
        Objects.requireNonNull(key);
        return currentOrEmpty().containsKey(key) || nextOrEmpty().containsKey(key);
    }

    public boolean containsValue(Object value) {
        Objects.requireNonNull(value);
        return currentOrEmpty().containsValue(value) || nextOrEmpty().containsValue(value);
    }

    public Collection<Object> values() {
        if (isEmpty()) {
            return new ArrayList<>();
        }
        Collection c = new ArrayList();
        c.addAll(currentOrEmpty().values());
        c.addAll(nextOrEmpty().values());
        return c;
    }

    public void putAll(Map<? extends String, ? extends Object> t) {
        for (Entry<? extends String, ? extends Object> entry : t.entrySet()) {
            put(entry.getKey(), entry.getValue());
        }
    }

    public Set<Map.Entry<String, Object>> entrySet() {
        if (isEmpty()) {
            return new HashSet<>();
        }
        Set entrySet = new HashSet();
        entrySet.addAll(currentOrEmpty().entrySet());
        entrySet.addAll(nextOrEmpty().entrySet());
        return entrySet;
    }

    public Set<String> keySet() {
        if (isEmpty()) {
            return new HashSet<>();
        }
        Set keySet = new HashSet();
        keySet.addAll(currentOrEmpty().keySet());
        keySet.addAll(nextOrEmpty().keySet());
        return keySet;
    }

    public Object get(Object key) {
        Objects.requireNonNull(key);
        Object value = nextOrEmpty().get(key);
        if (value != null) {
            return value;
        }
        if ("now".equals(key)) {
            return getNow();
        }
        return currentOrEmpty().get(key);
    }

    public Object remove(Object key) {
        Objects.requireNonNull(key);
        Object removed = currentOrEmpty().remove(key);
        return removed != null ? removed : nextOrEmpty().remove(key);
    }

    public Object put(String key, Object value) {
        registerWithSessionIfNecessary();
        Objects.requireNonNull(key);
        // Calls the getErrors() of the stored objects, which can take locks of their own. The errors are
        // added to the same map as the value, so that a concurrent next() advances both or neither.
        Map errors = new HashMap();
        storeErrorsIfPossible(errors, value);
        Map currentMap;
        Map nextMap;
        synchronized (this) {
            if (next == null && value != null) {
                next = new ConcurrentHashMap();
            }
            currentMap = currentOrEmpty();
            nextMap = nextOrEmpty();
        }
        currentMap.remove(key);
        if (value == null) {
            return nextMap.remove(key);
        }
        if (!errors.isEmpty()) {
            nextMap.putAll(errors);
        }
        return nextMap.put(key, value);
    }

    private void storeErrorsIfPossible(Map scope, Object value) {
        if (value == null) {
            return;
        }

        if (value instanceof Collection) {
            Collection values = (Collection) value;
            for (Object val : values) {
                storeErrorsIfPossible(scope, val);
            }
        }
        else if (value instanceof Map) {
            Map map = (Map) value;
            Collection keys = new LinkedList(map.keySet());
            for (Object key : keys) {
                Object val = map.get(key);
                storeErrorsIfPossible(map, val);
            }
        }
        else {
            MetaClass mc = GroovySystem.getMetaClassRegistry().getMetaClass(value.getClass());
            if (mc.hasProperty(value, ERRORS_PROPERTY) != null) {
                Object errors = mc.getProperty(value, ERRORS_PROPERTY);
                if (errors != null) {
                    scope.put(ERRORS_PREFIX + System.identityHashCode(value), errors);
                }
            }
        }
    }

    private void registerWithSessionIfNecessary() {
        if (registerWithSession) {
            GrailsWebRequest webRequest = (GrailsWebRequest) RequestContextHolder.currentRequestAttributes();
            HttpSession session = webRequest.getRequest().getSession(true);
            if (session.getAttribute(GrailsApplicationAttributes.FLASH_SCOPE) == null) {
                session.setAttribute(GrailsApplicationAttributes.FLASH_SCOPE, this);
            }
        }
    }
}
