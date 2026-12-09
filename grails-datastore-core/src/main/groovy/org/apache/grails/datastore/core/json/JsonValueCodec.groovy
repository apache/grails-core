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
package org.apache.grails.datastore.core.json

import java.beans.PropertyDescriptor
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Type

import groovy.transform.CompileStatic

import tools.jackson.core.JacksonException
import tools.jackson.databind.cfg.MapperBuilder
import tools.jackson.databind.json.JsonMapper

import org.springframework.beans.BeanUtils

import org.grails.datastore.mapping.model.PersistentProperty

/**
 * Writes the value of a property that is {@link org.grails.datastore.mapping.config.Property#isJson() stored as JSON}
 * to a JSON document and reads it back as the declared type of the property.
 *
 * <p>A datastore without a JSON type of its own uses this codec, so that a value reads back the same
 * from each of them. The mapper is configured as the one Hibernate creates for its own JSON type: the
 * defaults of Jackson 2 and every Jackson module found on the class path.</p>
 *
 * <p>A property declared as a {@code String} holds the JSON document itself, as it does with Hibernate's
 * JSON type: the text is stored and returned as it is, and is not written as a JSON string.</p>
 *
 * <p>A property declared as one of the JSON types of Grails ({@code org.grails.web.json.JSONObject},
 * {@code JSONArray} or their interface {@code JSONElement}) is written by the element itself and read back
 * as such an element, with objects and arrays nested in it as elements too.</p>
 *
 * <p>An instance keeps the serializers of the classes it has written and read, so it belongs to the
 * datastore that uses it and is not shared between class loaders.</p>
 *
 * @since 10.0.0
 */
@CompileStatic
class JsonValueCodec {

    private static final String JSON_ELEMENT = 'org.grails.web.json.JSONElement'
    private static final String JSON_OBJECT = 'org.grails.web.json.JSONObject'
    private static final String JSON_ARRAY = 'org.grails.web.json.JSONArray'

    private final JsonMapper mapper

    JsonValueCodec() {
        this(JsonValueCodec.classLoader)
    }

    /**
     * @param classLoader the class loader to find Jackson modules with
     */
    JsonValueCodec(ClassLoader classLoader) {
        mapper = JsonMapper.builderWithJackson2Defaults()
                .addModules(MapperBuilder.findModules(classLoader))
                .build()
    }

    /**
     * The declared type of a property, with its type arguments: {@code List<Address>} and not {@code List},
     * so that the elements are read back as addresses.
     *
     * @param property the property
     * @return the generic type its getter returns, or its class when the entity has no such getter
     */
    static Type typeOf(PersistentProperty property) {
        PropertyDescriptor descriptor = BeanUtils.getPropertyDescriptor(property.owner.javaClass, property.name)
        Method getter = descriptor?.readMethod
        getter != null ? getter.genericReturnType : property.type
    }

    /**
     * Whether a class is one of the JSON types of Grails, which a datastore stores as JSON without a
     * mapping that says so. The classes are named and not referenced, as they belong to the web layer.
     *
     * @param type the class, which may be {@code null}
     * @return true for {@code org.grails.web.json.JSONElement} and the classes that implement it
     */
    static boolean isJsonElementType(Class<?> type) {
        if (type == null) {
            return false
        }
        if (type.name == JSON_ELEMENT) {
            return true
        }
        for (Class<?> implemented : type.interfaces) {
            if (isJsonElementType(implemented)) {
                return true
            }
        }
        isJsonElementType(type.superclass)
    }

    /**
     * @param value the value of the property, which may be {@code null}
     * @param type the declared type of the property
     * @return the JSON document, or {@code null} for a {@code null} value
     */
    String write(Object value, Type type) {
        if (value == null) {
            return null
        }
        if (type == String) {
            return (String) value
        }
        if (isJsonElementType(value.getClass())) {
            return value.toString()
        }
        try {
            return mapper.writerFor(mapper.constructType(type)).writeValueAsString(value)
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Could not write a value of type [${value.getClass().name}] as JSON: ${e.message}", e)
        }
    }

    /**
     * @param json the JSON document, which may be {@code null}
     * @param type the declared type of the property
     * @return the value, or {@code null} for a {@code null} document
     */
    Object read(String json, Type type) {
        if (json == null || type == String) {
            return json
        }
        if (type instanceof Class && isJsonElementType((Class) type)) {
            return readElement(json, (Class) type)
        }
        try {
            return mapper.readValue(json, mapper.constructType(type))
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Could not read JSON as [${type.typeName}]: ${e.message}", e)
        }
    }

    /**
     * The JSON document of a value as maps, lists, texts, numbers and booleans, whatever classes the value
     * is made of. A query reads the value at a {@link JsonPropertyPath} from it.
     *
     * @param value the value of the property, which may be {@code null}
     * @param type the declared type of the property
     * @return the document, or {@code null} for a {@code null} value
     */
    Object tree(Object value, Type type) {
        String json = write(value, type)
        if (json == null) {
            return null
        }
        try {
            return mapper.readValue(json, Object)
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Could not read JSON: ${e.message}", e)
        }
    }

    private static Object readElement(String json, Class<?> type) {
        Class<?> elementType = type
        if (type.isInterface()) {
            String name = json.trim().startsWith('[') ? JSON_ARRAY : JSON_OBJECT
            elementType = Class.forName(name, true, type.classLoader)
        }
        try {
            return elementType.getConstructor(String).newInstance(json)
        } catch (InvocationTargetException e) {
            throw new IllegalArgumentException("Could not read JSON as [${type.name}]: ${e.cause.message}", e.cause)
        }
    }

    /**
     * A copy of a value that shares no state with it: the value written to JSON and read back.
     *
     * @param value the value of the property, which may be {@code null}
     * @param type the declared type of the property
     * @return the copy
     */
    Object copy(Object value, Type type) {
        read(write(value, type), type)
    }
}
