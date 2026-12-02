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
package org.grails.forge.build

import groovy.transform.CompileStatic

@CompileStatic
class BuildProperties {

    private final Map<String, Property> propertyMap = new LinkedHashMap<>()

    void putAll(Map<String, String> map) {
        for (String k : map.keySet()) {
            put(k, map.get(k))
        }
    }

    void put(String key, String value) {
        propertyMap.put(key, new Property() {
            @Override
            String getKey() {
                return key
            }

            @Override
            String getValue() {
                return value
            }
        })
    }

    /**
     * @param key the name of a property
     * @return its value, or {@code null} when it is not set
     * @since 10.0
     */
    String get(String key) {
        Property property = propertyMap.get(key)
        return property == null || property.isComment() ? null : property.getValue()
    }

    void addComment(String comment) {
        propertyMap.put(comment, (Comment) () -> comment)
    }

    List<Property> getProperties() {
        return new ArrayList<>(propertyMap.values())
    }
}
