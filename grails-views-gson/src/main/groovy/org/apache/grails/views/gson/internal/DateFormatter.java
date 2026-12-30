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

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Formats dates with the date format, locale and time zone of a JSON generator, from any thread. A class of its own
 * rather than a method of the generators, which a method of an application's generator could override by accident.
 *
 * @since 10.0
 */
public final class DateFormatter {

    private final String pattern;
    private final Locale locale;
    private final TimeZone timeZone;

    /**
     * A formatter that is taken while it is in use, since {@link SimpleDateFormat} is not thread safe.
     */
    private final AtomicReference<SimpleDateFormat> idleFormat = new AtomicReference<>();

    /**
     * @param pattern the pattern of {@link SimpleDateFormat}
     * @param locale the locale
     * @param timeZone the time zone
     */
    public DateFormatter(String pattern, Locale locale, TimeZone timeZone) {
        this.pattern = pattern;
        this.locale = locale;
        this.timeZone = timeZone;
    }

    /**
     * @param date a date
     * @return the formatted date
     */
    public String format(Date date) {
        SimpleDateFormat format = idleFormat.getAndSet(null);
        if (format == null) {
            format = new SimpleDateFormat(pattern, locale);
            format.setTimeZone(timeZone);
        }
        String formatted = format.format(date);
        idleFormat.set(format);
        return formatted;
    }
}
