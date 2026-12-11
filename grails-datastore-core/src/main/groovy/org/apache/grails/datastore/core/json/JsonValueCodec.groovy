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
import java.util.function.Supplier

import groovy.transform.CompileStatic

import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.cfg.MapperBuilder
import tools.jackson.databind.json.JsonMapper

import org.springframework.beans.BeanUtils
import org.springframework.beans.factory.BeanFactory

import org.grails.datastore.mapping.model.PersistentProperty

/**
 * Writes the value of a property that is {@link org.grails.datastore.mapping.config.Property#isJson() stored as JSON}
 * to a JSON document and reads it back as the declared type of the property.
 *
 * <p>Every datastore writes and reads the values with this codec, so that a value reads back the same from
 * each of them. A codec created with the bean factory of an application writes and reads them with the
 * application's {@code JsonMapper}, as Grails finds it to render JSON: the only or primary {@code JsonMapper}
 * bean, or else Spring Boot's bean {@code jacksonJsonMapper}. The mapper is looked up when a value is first
 * written or read, not when the codec is created, since a datastore is created while the application context is
 * still starting. Without a bean factory, or without such a bean, the codec uses a mapper configured as the one
 * Hibernate creates for its own JSON type: the defaults of Jackson 2 and every Jackson module found on the
 * class path.</p>
 *
 * <p>A property declared as a {@code String} holds the JSON document itself, as it does with Hibernate's
 * JSON type: the text is stored and returned as it is, and is not written as a JSON string.</p>
 *
 * <p>A property declared as one of the JSON types of Grails ({@code org.grails.web.json.JSONObject},
 * {@code JSONArray} or their interface {@code JSONElement}) is written by the element itself and read back
 * as such an element, with objects and arrays nested in it as elements too.</p>
 *
 * <p>An instance keeps the mapper it found, and the mapper the serializers of the classes it has written and
 * read, so it belongs to the datastore that uses it and is not shared between applications or class loaders.</p>
 *
 * @since 10.0.0
 */
@CompileStatic
class JsonValueCodec {

    private static final String JSON_ELEMENT = 'org.grails.web.json.JSONElement'
    private static final String JSON_OBJECT = 'org.grails.web.json.JSONObject'
    private static final String JSON_ARRAY = 'org.grails.web.json.JSONArray'

    /**
     * The name of Spring Boot's {@code JsonMapper} bean.
     */
    private static final String JACKSON_JSON_MAPPER = 'jacksonJsonMapper'

    private final Supplier<? extends BeanFactory> beanFactory
    private final Object lock = new Object()
    private volatile JsonMapper mapper

    /**
     * A codec with a mapper of its own, for a datastore without an application.
     */
    JsonValueCodec() {
        this((Supplier<? extends BeanFactory>) null)
    }

    /**
     * A codec with the application's {@code JsonMapper}.
     *
     * @param beanFactory gives the bean factory of the application when a value is first written or read; when it is
     * {@code null} or gives {@code null}, or the bean factory has no such mapper, the codec uses a mapper of its own
     */
    JsonValueCodec(Supplier<? extends BeanFactory> beanFactory) {
        this.beanFactory = beanFactory
    }

    private JsonMapper mapper() {
        JsonMapper found = mapper
        if (found == null) {
            synchronized (lock) {
                found = mapper
                if (found == null) {
                    found = applicationMapper(beanFactory?.get()) ?: JsonMapper.builderWithJackson2Defaults()
                            .addModules(MapperBuilder.findModules(JsonValueCodec.classLoader))
                            .build()
                    mapper = found
                }
            }
        }
        found
    }

    /**
     * The application's {@code JsonMapper}, found as Grails finds it to render JSON.
     */
    private static JsonMapper applicationMapper(BeanFactory beanFactory) {
        if (beanFactory == null) {
            return null
        }
        JsonMapper found = beanFactory.getBeanProvider(JsonMapper).getIfUnique()
        if (found == null && beanFactory.containsBean(JACKSON_JSON_MAPPER)) {
            found = beanFactory.getBean(JACKSON_JSON_MAPPER, JsonMapper)
        }
        found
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
        JsonMapper jsonMapper = mapper()
        try {
            return jsonMapper.writerFor(jsonMapper.constructType(type)).writeValueAsString(value)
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
        JsonMapper jsonMapper = mapper()
        try {
            return jsonMapper.readValue(json, jsonMapper.constructType(type))
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Could not read JSON as [${type.typeName}]: ${e.message}", e)
        }
    }

    /**
     * The JSON document of a value as maps, lists, texts, numbers and booleans, whatever classes the value
     * is made of. A query reads the value at a {@link JsonPropertyPath} from it.
     *
     * <p>It is the document as it is stored, parsed as a tree, so that the type information a mapper with
     * default typing writes stays in it as the members and arrays a database finds.</p>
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
            return plain(mapper().readTree(json))
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Could not read JSON: ${e.message}", e)
        }
    }

    private static Object plain(JsonNode node) {
        if (node.isObject()) {
            Map<String, Object> members = new LinkedHashMap<>()
            for (Map.Entry<String, JsonNode> member : node.properties()) {
                members.put(member.key, plain(member.value))
            }
            return members
        }
        if (node.isArray()) {
            List<Object> elements = new ArrayList<>(node.size())
            for (JsonNode element : node) {
                elements.add(plain(element))
            }
            return elements
        }
        if (node.isString()) {
            return node.stringValue()
        }
        if (node.isNumber()) {
            return node.numberValue()
        }
        if (node.isBoolean()) {
            return node.booleanValue()
        }
        null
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
