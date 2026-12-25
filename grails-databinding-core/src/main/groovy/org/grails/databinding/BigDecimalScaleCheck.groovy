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
package org.grails.databinding

import groovy.transform.CompileStatic

import org.grails.databinding.xml.GPathResultMap

/**
 * Finds a {@code BigDecimal} with a scale beyond {@link #MAX_SCALE} either way in a value that data binding binds,
 * converts, or uses as the identifier of a domain class instance to look up.
 */
@CompileStatic
final class BigDecimalScaleCheck {

    /**
     * The largest scale, either way, of a {@code BigDecimal} that is bound. A {@code BigDecimal} with a scale beyond
     * it, such as {@code 1e-1001} or {@code 1e1001}, is not bound, nor is a list, an array or a map that holds one at
     * any depth: the property gets a binding error, as it does for a value that cannot be converted. Such a number is
     * not converted either, and no domain class instance is looked up by it.
     * <p>
     * Converting a {@code BigDecimal} to a {@code Long}, an {@code Integer} or a {@code BigInteger}, or rounding it
     * with {@code setScale}, takes time that grows faster than its scale: on JDK 17 about four seconds for
     * {@code 1e-9999999}, and minutes for {@code 1e-99999999}. A JSON request body passes such a number to the binder
     * as a {@code BigDecimal}, so without the limit a body of about 20 bytes held a request thread for minutes.
     */
    static final int MAX_SCALE = 1000

    private BigDecimalScaleCheck() {
    }

    /**
     * @param value a value to bind, or an identifier to look up a domain class instance by
     * @param checked the lists, arrays and maps known to hold no such number, which are not looked into again, and to
     * which the ones looked into are added if none holds one; or {@code null}
     * @return a {@code NumberFormatException} when the value is a {@code BigDecimal} with a scale beyond
     * {@link #MAX_SCALE} either way, or a list, an array or a map that holds one at any depth, and otherwise
     * {@code null}
     */
    static NumberFormatException check(Object value, Set<Object> checked) {
        findScaleError(value, checked, true)
    }

    /**
     * @param value a value to convert, or an identifier to look up a domain class instance by, which may also be the
     * map that the binder binds the instance from
     * @return a {@code NumberFormatException} when the value is a {@code BigDecimal} with a scale beyond
     * {@link #MAX_SCALE} either way, or a list or an array that holds one at any depth outside a map, and otherwise
     * {@code null}. A map is not looked into, because the binder binds a map to an object one property at a time and
     * checks each value.
     */
    static NumberFormatException checkOutsideMaps(Object value) {
        findScaleError(value, null, false)
    }

    private static NumberFormatException findScaleError(Object value, Set<Object> checked, boolean intoMaps) {
        if (!isContainer(value, intoMaps)) {
            return scaleError(value)
        }
        // a loop rather than recursion, so a deeply nested value cannot overflow the stack, and each list, array
        // or map is looked into once, so a value that holds itself ends the loop
        Deque<Object> containers = new ArrayDeque<Object>()
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>())
        containers.push(value)
        while (!containers.empty) {
            Object container = containers.pop()
            if ((checked != null && checked.contains(container)) || !visited.add(container)) {
                continue
            }
            Iterable<Object> elements
            if (container instanceof Map) {
                // a map of request data may support no more than keySet() and get()
                Map map = (Map) container
                elements = map.keySet().collect { Object key -> map.get(key) }
            } else if (container instanceof Object[]) {
                elements = Arrays.asList((Object[]) container)
            } else {
                elements = (Collection<Object>) container
            }
            for (Object element : elements) {
                if (isContainer(element, intoMaps)) {
                    containers.push(element)
                } else {
                    NumberFormatException error = scaleError(element)
                    if (error != null) {
                        return error
                    }
                }
            }
        }
        if (checked != null) {
            checked.addAll(visited)
        }
        null
    }

    private static boolean isContainer(Object value, boolean intoMaps) {
        // an XML element holds text only
        value instanceof Collection || value instanceof Object[] ||
                (intoMaps && value instanceof Map && !(value instanceof GPathResultMap))
    }

    private static NumberFormatException scaleError(Object value) {
        if (value instanceof BigDecimal) {
            int scale = ((BigDecimal) value).scale()
            if (scale > MAX_SCALE || scale < -MAX_SCALE) {
                return new NumberFormatException('A number with the scale ' + scale + ' is not bound: the scale may be at most ' +
                        MAX_SCALE + ' either way')
            }
        }
        null
    }
}
