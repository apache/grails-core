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
package org.apache.grails.data.hibernate5.core.json

import java.lang.reflect.ParameterizedType as JavaParameterizedType
import java.lang.reflect.Type
import java.nio.charset.StandardCharsets
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types

import groovy.transform.CompileStatic

import org.hibernate.HibernateException
import org.hibernate.dialect.Dialect
import org.hibernate.dialect.H2Dialect
import org.hibernate.dialect.MySQLDialect
import org.hibernate.dialect.PostgreSQL81Dialect
import org.hibernate.engine.spi.SharedSessionContractImplementor
import org.hibernate.type.CompositeType
import org.hibernate.type.CustomType
import org.hibernate.usertype.ParameterizedType
import org.hibernate.usertype.UserType

import org.apache.grails.datastore.core.json.JsonValueCodec

/**
 * The Hibernate type of a property that is {@link org.grails.datastore.mapping.config.Property#isJson() stored as JSON}:
 * the value, whatever its Java type, is written to one JSON document with {@link JsonValueCodec} and read back as
 * the declared type of the property.
 *
 * <p>Hibernate 5 has no JSON type of its own, so the column and the way a document is bound to it depend on the
 * database: a {@code jsonb} column on PostgreSQL, bound as a value of an unspecified type for the server to convert;
 * a {@code json} column on MySQL and MariaDB, bound as text; a {@code json} column on H2, bound as the bytes of the
 * document, as H2 stores text bound to a JSON column as a JSON string; and the character large object type of the
 * dialect on any other database, bound as text.</p>
 *
 * <p>The value is mutable, so Hibernate keeps a copy of the value it loaded or wrote, made by writing the value to
 * JSON and reading it back, and two values are equal when they write the same document. A value changed in place,
 * an element added to a list or a field of an object set, is therefore written by the next flush.</p>
 *
 * @since 10.0.0
 */
@CompileStatic
class JsonUserType implements UserType, ParameterizedType {

    /**
     * The parameter that holds the declared type of the property, a {@link Type} with its type arguments.
     */
    public static final String VALUE_TYPE = 'valueType'

    /**
     * The parameter that holds the {@link JsonValueCodec} that writes and reads the values, shared by the
     * properties of a session factory.
     */
    public static final String CODEC = 'codec'

    /**
     * The parameter that holds how a document is bound to its column: {@link #BIND_TEXT}, {@link #BIND_OTHER}
     * or {@link #BIND_BYTES}.
     */
    public static final String BINDING = 'binding'

    /**
     * The parameter that holds the SQL type of the column, which a criterion on a path into the document reads it by.
     */
    public static final String COLUMN_TYPE = 'columnType'

    /**
     * Binds a document as text.
     */
    public static final String BIND_TEXT = 'text'

    /**
     * Binds a document as an object of an unspecified SQL type, which PostgreSQL converts to the type of the column.
     */
    public static final String BIND_OTHER = 'other'

    /**
     * Binds a document as its UTF-8 bytes, which H2 reads as a JSON document and not as a JSON string.
     */
    public static final String BIND_BYTES = 'bytes'

    /**
     * The length the character large object type of a dialect that sizes it is given: 1 GiB, the largest
     * that Db2 still logs.
     */
    private static final long LARGE_OBJECT_LENGTH = 1024L * 1024L * 1024L

    private Type valueType = Object
    private Class<?> valueClass = Object
    private JsonValueCodec codec
    private String binding = BIND_TEXT
    private int sqlType = Types.VARCHAR
    private String columnType

    /**
     * The SQL type of a column that stores JSON documents, when the mapping names none.
     *
     * @param dialect the dialect of the database
     * @return {@code jsonb} on PostgreSQL, {@code json} on MySQL, MariaDB and H2, and the character large
     * object type of the dialect on any other database
     */
    static String defaultSqlType(Dialect dialect) {
        if (dialect instanceof PostgreSQL81Dialect) {
            return 'jsonb'
        }
        if (dialect instanceof MySQLDialect || dialect instanceof H2Dialect) {
            return 'json'
        }
        dialect.getTypeName(Types.CLOB, LARGE_OBJECT_LENGTH, 0, 0)
    }

    /**
     * How a document is bound to a column of a type.
     *
     * @param dialect the dialect of the database
     * @param sqlType the SQL type of the column
     * @return one of {@link #BIND_TEXT}, {@link #BIND_OTHER} and {@link #BIND_BYTES}
     */
    static String bindingOf(Dialect dialect, String sqlType) {
        if (dialect instanceof PostgreSQL81Dialect) {
            return BIND_OTHER
        }
        if (dialect instanceof H2Dialect && sqlType != null && sqlType.trim().toLowerCase(Locale.ENGLISH).startsWith('json')) {
            return BIND_BYTES
        }
        BIND_TEXT
    }

    /**
     * Whether a Hibernate type holds a JSON document: it is this type, or a component with a property that
     * holds one.
     *
     * @param type the type of a property
     * @return true if a value of the type can change in place without its owner knowing
     */
    static boolean holdsJson(org.hibernate.type.Type type) {
        if (type instanceof CustomType) {
            return ((CustomType) type).userType instanceof JsonUserType
        }
        if (type instanceof CompositeType) {
            for (org.hibernate.type.Type subtype : ((CompositeType) type).subtypes) {
                if (holdsJson(subtype)) {
                    return true
                }
            }
        }
        false
    }

    @Override
    void setParameterValues(Properties parameters) {
        Object type = parameters?.get(VALUE_TYPE)
        if (type instanceof Type) {
            valueType = (Type) type
            valueClass = rawClassOf(valueType)
        }
        Object sharedCodec = parameters?.get(CODEC)
        codec = sharedCodec instanceof JsonValueCodec ? (JsonValueCodec) sharedCodec : new JsonValueCodec()
        binding = parameters?.getProperty(BINDING) ?: BIND_TEXT
        columnType = parameters?.getProperty(COLUMN_TYPE)
        sqlType = binding == BIND_OTHER ? Types.OTHER : binding == BIND_BYTES ? Types.VARBINARY : Types.VARCHAR
    }

    /**
     * @return the SQL type of the column, or {@code null} when it is not known
     */
    String getColumnType() {
        columnType
    }

    @Override
    int[] sqlTypes() {
        [sqlType] as int[]
    }

    @Override
    Class returnedClass() {
        valueClass
    }

    @Override
    boolean equals(Object x, Object y) throws HibernateException {
        if (x.is(y)) {
            return true
        }
        if (x == null || y == null) {
            return false
        }
        write(x) == write(y)
    }

    @Override
    int hashCode(Object x) throws HibernateException {
        x == null ? 0 : write(x).hashCode()
    }

    @Override
    Object nullSafeGet(ResultSet rs, String[] names, SharedSessionContractImplementor session, Object owner) throws HibernateException, SQLException {
        read(rs.getString(names[0]))
    }

    @Override
    void nullSafeSet(PreparedStatement st, Object value, int index, SharedSessionContractImplementor session) throws HibernateException, SQLException {
        String json = write(value)
        if (json == null) {
            st.setNull(index, sqlType)
        }
        else if (binding == BIND_OTHER) {
            st.setObject(index, json, Types.OTHER)
        }
        else if (binding == BIND_BYTES) {
            st.setBytes(index, json.getBytes(StandardCharsets.UTF_8))
        }
        else {
            st.setString(index, json)
        }
    }

    @Override
    Object deepCopy(Object value) throws HibernateException {
        value == null ? null : jsonCodec().copy(value, valueType)
    }

    @Override
    boolean isMutable() {
        true
    }

    @Override
    Serializable disassemble(Object value) throws HibernateException {
        write(value)
    }

    @Override
    Object assemble(Serializable cached, Object owner) throws HibernateException {
        read((String) cached)
    }

    @Override
    Object replace(Object original, Object target, Object owner) throws HibernateException {
        deepCopy(original)
    }

    private String write(Object value) {
        jsonCodec().write(value, valueType)
    }

    private Object read(String json) {
        jsonCodec().read(json, valueType)
    }

    private JsonValueCodec jsonCodec() {
        if (codec == null) {
            codec = new JsonValueCodec()
        }
        codec
    }

    private static Class<?> rawClassOf(Type type) {
        if (type instanceof Class) {
            return (Class<?>) type
        }
        if (type instanceof JavaParameterizedType) {
            return rawClassOf(((JavaParameterizedType) type).rawType)
        }
        Object
    }
}
