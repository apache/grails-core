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
package org.apache.grails.data.hibernate7.core.json

import groovy.transform.CompileStatic

import org.hibernate.type.descriptor.WrapperOptions
import org.hibernate.type.descriptor.java.JavaType
import org.hibernate.type.format.FormatMapper

import org.apache.grails.datastore.core.json.JsonValueCodec

/**
 * Writes and reads the values Hibernate stores as JSON with the codec the other GORM datastores use, so
 * that a value reads back the same from each of them, and a JSON element of Grails as such an element.
 *
 * <p>It is the JSON format mapper of a session factory unless the configuration names another with
 * {@code hibernate.type.json_format_mapper}. The session factory of an application gets one with a codec that
 * writes and reads with the application's {@code JsonMapper}.</p>
 *
 * @since 10.0.0
 */
@CompileStatic
class GrailsJsonFormatMapper implements FormatMapper {

    private final JsonValueCodec codec

    /**
     * A format mapper with a mapper of its own, as Hibernate creates one that a configuration names by its class.
     */
    GrailsJsonFormatMapper() {
        this(new JsonValueCodec())
    }

    /**
     * @param codec the codec that writes and reads the values
     */
    GrailsJsonFormatMapper(JsonValueCodec codec) {
        this.codec = codec
    }

    @Override
    <T> T fromString(CharSequence charSequence, JavaType<T> javaType, WrapperOptions wrapperOptions) {
        (T) codec.read(charSequence?.toString(), javaType.javaType)
    }

    @Override
    <T> String toString(T value, JavaType<T> javaType, WrapperOptions wrapperOptions) {
        codec.write(value, javaType.javaType)
    }
}
