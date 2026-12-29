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
package org.apache.grails.views.gson.internal;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Timestamp;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import groovy.json.DefaultJsonGenerator;
import groovy.json.JsonGenerator;
import org.apache.groovy.json.internal.CharBuf;

import grails.plugin.json.converters.InstantJsonConverter;
import grails.plugin.json.converters.LocalDateJsonConverter;
import grails.plugin.json.converters.LocalDateTimeJsonConverter;
import grails.plugin.json.converters.LocalTimeJsonConverter;
import grails.plugin.json.converters.OffsetDateTimeJsonConverter;
import grails.plugin.json.converters.OffsetTimeJsonConverter;
import grails.plugin.json.converters.PeriodJsonConverter;
import grails.plugin.json.converters.ZonedDateTimeJsonConverter;
import grails.plugin.json.view.JsonViewGenerator;
import org.apache.grails.views.gson.internal.converters.SimpleTypeJsonConverter;

/**
 * A {@link JsonGenerator} that writes the same JSON as {@link DefaultJsonGenerator} for the same options, without the
 * garbage that class creates for each value.
 *
 * <p>A streaming builder calls {@link #toJson(Object)} for each name and each value, and each call gets a new
 * {@link CharBuf}. The number methods of {@code CharBuf} create a cache of about 50 KB per buffer and number type, so
 * that writing a single number costs as much as a large response. This generator appends the text of numbers directly,
 * and writes strings, numbers, booleans and dates that need no conversion or escaping without a buffer.</p>
 *
 * <p>A subclass other than {@link JsonViewGenerator} may override how values are excluded or converted, so it is asked
 * about each value, as {@link DefaultJsonGenerator} asks it.</p>
 *
 * @since 10.0
 */
public class LeanJsonGenerator extends DefaultJsonGenerator {

    private static final List<Class<?>> SCALAR_TYPES = List.of(String.class, Boolean.class, Integer.class, Long.class,
            Short.class, Byte.class, Double.class, Float.class, BigDecimal.class, BigInteger.class,
            Date.class, Timestamp.class);

    private static final int LAST_ASCII_PRINTABLE = 126;

    /**
     * The converters of JSON views, which always give the same answer for a type. The answer of any other converter,
     * including a subclass of one of these, may change from one value to the next.
     */
    private static final Set<Class<?>> FIXED_CONVERTERS = Set.of(InstantJsonConverter.class,
            LocalDateJsonConverter.class, LocalDateTimeJsonConverter.class, LocalTimeJsonConverter.class,
            OffsetDateTimeJsonConverter.class, OffsetTimeJsonConverter.class, PeriodJsonConverter.class,
            ZonedDateTimeJsonConverter.class, SimpleTypeJsonConverter.class);

    /**
     * Writes the same JSON as the generator that {@code StreamingJsonDelegate} uses when it is given none.
     */
    public static final JsonGenerator DEFAULT = new LeanJsonGenerator(new JsonGenerator.Options());

    private final Converter[] converterArray;

    /**
     * Whether this is a generator of Grails itself, whose methods no application overrides.
     */
    private final boolean stock;

    /**
     * The scalar types that no converter handles and that are not excluded. Empty if this generator is not
     * {@link #stock} or if any converter is not one of {@link #FIXED_CONVERTERS}, so that the generator and its
     * converters are asked for each value.
     */
    private final Set<Class<?>> directTypes = new HashSet<>();

    /**
     * A formatter that is taken while it is in use, since {@link SimpleDateFormat} is not thread safe.
     */
    private final AtomicReference<SimpleDateFormat> idleDateFormat = new AtomicReference<>();

    /**
     * @param options the generator options
     */
    public LeanJsonGenerator(JsonGenerator.Options options) {
        super(options);
        this.converterArray = converters.toArray(new Converter[0]);
        this.stock = getClass() == JsonViewGenerator.class || getClass() == LeanJsonGenerator.class;
        // calls no method that a subclass can override, since the fields of the subclass are not initialized yet
        if (stock && converters.stream().allMatch(converter -> FIXED_CONVERTERS.contains(converter.getClass()))) {
            for (Class<?> type : SCALAR_TYPES) {
                if (firstConverter(type) == null && !super.shouldExcludeType(type)) {
                    directTypes.add(type);
                }
            }
        }
    }

    @Override
    public String toJson(Object object) {
        if (object != null && directTypes.contains(object.getClass())) {
            if (object instanceof String string) {
                if (isPlain(string)) {
                    return '"' + string + '"';
                }
            }
            else if (object instanceof Date date) {
                return '"' + formatDate(date) + '"';
            }
            else if (isFinite(object)) {
                return object.toString();
            }
        }
        return super.toJson(object);
    }

    @Override
    public boolean isExcludingValues(Object value) {
        if (stock && excludedFieldTypes.isEmpty()) {
            return value == null && excludeNulls;
        }
        return super.isExcludingValues(value);
    }

    @Override
    protected Converter findConverter(Class<?> type) {
        if (!stock) {
            return super.findConverter(type);
        }
        return directTypes.contains(type) ? null : firstConverter(type);
    }

    private Converter firstConverter(Class<?> type) {
        for (Converter converter : converterArray) {
            if (converter.handles(type)) {
                return converter;
            }
        }
        return null;
    }

    @Override
    protected void writeNumber(Class<?> numberClass, Number value, CharBuf buffer) {
        if (isFinite(value)) {
            buffer.addString(value.toString());
        }
        else {
            // reports that the number has no JSON representation
            super.writeNumber(numberClass, value, buffer);
        }
    }

    @Override
    protected void writeArray(Class<?> arrayClass, Object array, CharBuf buffer) {
        Class<?> componentType = arrayClass.getComponentType();
        if (!componentType.isPrimitive() || componentType == boolean.class || componentType == char.class) {
            super.writeArray(arrayClass, array, buffer);
            return;
        }
        buffer.addChar('[');
        int length = Array.getLength(array);
        for (int i = 0; i < length; i++) {
            if (i > 0) {
                buffer.addChar(',');
            }
            buffer.addString(Array.get(array, i).toString());
        }
        buffer.addChar(']');
    }

    @Override
    protected void writeDate(Date date, CharBuf buffer) {
        buffer.addQuoted(formatDate(date));
    }

    /**
     * @param date a date
     * @return the date in the date format, time zone and locale of the generator options
     */
    protected String formatDate(Date date) {
        SimpleDateFormat formatter = idleDateFormat.getAndSet(null);
        if (formatter == null) {
            formatter = new SimpleDateFormat(dateFormat, dateLocale);
            formatter.setTimeZone(timezone);
        }
        String formatted = formatter.format(date);
        idleDateFormat.set(formatter);
        return formatted;
    }

    private static boolean isFinite(Object value) {
        if (value instanceof Double number) {
            return Double.isFinite(number);
        }
        return !(value instanceof Float number) || Float.isFinite(number);
    }

    /**
     * Whether a string is written as it is between quotes, by the rules of {@link CharBuf#addJsonEscapedString(String)}.
     */
    private boolean isPlain(String string) {
        for (int i = 0; i < string.length(); i++) {
            char c = string.charAt(i);
            if (c < ' ' || c == '"' || c == '\\' || (c > LAST_ASCII_PRINTABLE && !disableUnicodeEscaping)) {
                return false;
            }
        }
        return true;
    }
}
