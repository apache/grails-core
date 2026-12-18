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
package org.grails.databinding.converters.web

import java.text.DecimalFormat
import java.text.NumberFormat
import java.text.ParsePosition
import java.util.regex.Pattern

import groovy.transform.CompileStatic

import jakarta.servlet.http.HttpServletRequest

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.web.servlet.LocaleResolver

import grails.databinding.converters.ValueConverter
import org.grails.databinding.BigDecimalScaleCheck
import org.grails.web.servlet.mvc.GrailsWebRequest

/**
 * A ValueConverter that knows how to convert a String to any numeric type and is Locale aware.  The
 * converter will use the Locale of the current request if being invoked as part of a
 * request, otherwise will use Locale.getDefault()
 *
 * <p>With {@link #parsePlainNumbersFirst} on, its default, a String in the form a browser submits from an
 * {@code <input type="number">} is read in that form first, whatever the Locale: for a decimal target type
 * ({@code double}, {@code float}, {@code BigDecimal}) a valid floating-point number as HTML defines it, such as
 * {@code 1280.5}, {@code -0.5} or {@code 1e3}, and for an integral target type a string of ASCII digits with an
 * optional leading minus, such as {@code 1280}. Any other String is parsed with the Locale's {@code NumberFormat},
 * so {@code 1.280,5} binds as 1280.5 in German, and {@code 1.280} binds as 1280 to an integral type there.</p>
 *
 * @author Jeff Brown
 * @since 2.3
 *
 */
@CompileStatic
class LocaleAwareNumberConverter implements ValueConverter {

    // HTML's valid floating-point number: https://html.spec.whatwg.org/multipage/common-microsyntaxes.html#valid-floating-point-number
    private static final Pattern FLOATING_POINT_NUMBER = Pattern.compile(/-?(?:\d+(?:\.\d+)?|\.\d+)(?:[eE][-+]?\d+)?/)
    private static final Pattern INTEGER = Pattern.compile(/-?\d+/)
    // the longest text read as a BigInteger or a BigDecimal, whose construction takes more than linear time in the
    // length: the same bound SimpleDataBinder sets on a text it converts to either type before any converter sees it
    private static final int MAX_BIG_NUMBER_LENGTH = 1000

    Class<?> targetType

    @Autowired(required=false)
    LocaleResolver localeResolver

    /**
     * Whether a String in the plain form a number input submits is read in that form before the Locale's
     * {@code NumberFormat} is tried. With {@code false}, every String is parsed with the Locale's
     * {@code NumberFormat}, as before Grails 9. Set from {@code grails.databinding.parsePlainNumbersFirst}.
     */
    boolean parsePlainNumbersFirst = true

    @Override
    boolean canConvert(Object value) {
        value instanceof String
    }

    @Override
    Object convert(Object value) {
        def trimmedValue = value.toString().trim()
        if (parsePlainNumbersFirst) {
            def plainNumber = parsePlainNumber(trimmedValue)
            if (plainNumber != null) {
                return plainNumber
            }
        }
        def formatter = numberFormatter
        def valueToParse = replaceAsciiMinusWithLocaleMinus(formatter, trimmedValue)
        def parsePosition = new ParsePosition(0)
        def number = formatter.parse(valueToParse, parsePosition)
        if (valueToParse.isEmpty() && getTargetType() != null && !getTargetType().isPrimitive()) {
            return null
        }
        if (number == null || parsePosition.index != valueToParse.size()) {
            throw new NumberFormatException("Unable to parse number [${value}]")
        }
        number.asType(getTargetType())
    }

    /**
     * @return the value of the String in the plain form a number input submits, or {@code null} when the String is
     * not in that form for the target type, or the target type is not one of Java's numeric types
     * @throws NumberFormatException when the value is out of range for the target type, a {@code BigDecimal}
     * or {@code BigInteger} text is longer than 1000 characters, or a {@code BigDecimal} has a scale beyond
     * {@link BigDecimalScaleCheck#MAX_SCALE} either way
     */
    protected Object parsePlainNumber(String value) {
        Class<?> type = getTargetType()
        if (type in [BigDecimal, Double, Double.TYPE, Float, Float.TYPE]) {
            if (!FLOATING_POINT_NUMBER.matcher(value).matches()) {
                return null
            }
            if (type == BigDecimal) {
                checkBigNumberLength(value)
                def number = new BigDecimal(value)
                def scaleError = BigDecimalScaleCheck.checkOutsideMaps(number)
                if (scaleError != null) {
                    throw scaleError
                }
                return number
            }
            Number number = type in [Float, Float.TYPE] ? (Number) Float.valueOf(value) : (Number) Double.valueOf(value)
            if (Double.isInfinite(number.doubleValue())) {
                // as in HTML, a number beyond the range of the type is an error, not an infinity
                throw new NumberFormatException("Number [${abbreviate(value)}] is out of range for ${type.simpleName}")
            }
            return number
        }
        if (type in [BigInteger, Long, Long.TYPE, Integer, Integer.TYPE, Short, Short.TYPE, Byte, Byte.TYPE]) {
            if (!INTEGER.matcher(value).matches()) {
                return null
            }
            if (type == BigInteger) {
                checkBigNumberLength(value)
                return new BigInteger(value)
            }
            try {
                switch (type) {
                    case [Long, Long.TYPE]: return Long.valueOf(value)
                    case [Integer, Integer.TYPE]: return Integer.valueOf(value)
                    case [Short, Short.TYPE]: return Short.valueOf(value)
                    default: return Byte.valueOf(value)
                }
            } catch (NumberFormatException ignored) {
                // the text is digits, so it is out of range for the type
                throw new NumberFormatException("Number [${abbreviate(value)}] is out of range for ${type.simpleName}")
            }
        }
        null
    }

    private static void checkBigNumberLength(String value) {
        if (value.length() > MAX_BIG_NUMBER_LENGTH) {
            throw new NumberFormatException('A text of ' + value.length() + ' characters is not converted to a number: ' +
                    'the text may have at most ' + MAX_BIG_NUMBER_LENGTH + ' characters')
        }
    }

    private static String abbreviate(String value) {
        value.length() > 40 ? value.substring(0, 40) + '...' : value
    }

    protected String replaceAsciiMinusWithLocaleMinus(NumberFormat formatter, String value) {
        if (formatter instanceof DecimalFormat && value.startsWith('-')) {
            char minusSign = formatter.decimalFormatSymbols.minusSign
            if (minusSign != '-' as char) {
                return String.valueOf(minusSign) + value.substring(1)
            }
        }
        value
    }

    protected NumberFormat getNumberFormatter() {
        NumberFormat.getInstance(getLocale())
    }

    protected Locale getLocale() {
        def locale
        def request = GrailsWebRequest.lookup()?.request
        if (request instanceof HttpServletRequest) {
            locale = localeResolver?.resolveLocale(request)
        }
        if (locale == null) {
            locale = Locale.default
        }
        return locale
    }
}
