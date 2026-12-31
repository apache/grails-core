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
package org.grails.web.beans

import java.beans.PropertyEditor
import java.beans.PropertyEditorSupport

import org.springframework.beans.PropertyEditorRegistrar
import org.springframework.beans.PropertyEditorRegistry
import org.springframework.beans.PropertyEditorRegistrySupport
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockServletContext
import org.springframework.web.context.WebApplicationContext

import spock.lang.Specification

import org.grails.web.servlet.mvc.GrailsWebRequest

class PropertyEditorRegistryUtilsSpec extends Specification {

    private static final Date DATE = new GregorianCalendar(2026, Calendar.MARCH, 4).time

    void 'both registries format #type.name the same way in #locale'() {
        given:
        def registered = new PropertyEditorRegistrySupport()
        PropertyEditorRegistryUtils.registerCustomEditors(null, registered, locale)
        def created = PropertyEditorRegistryUtils.createPropertyEditorRegistry(null, locale)

        expect:
        text(registered, type, value) == expected
        text(created, type, value) == expected

        where:
        locale         | type       | value     || expected
        Locale.US      | BigDecimal | 1234.5    || '1,234.5'
        Locale.GERMANY | BigDecimal | 1234.5    || '1.234,5'
        Locale.US      | BigInteger | 1234G     || '1,234'
        Locale.GERMANY | Double     | 1234.5d   || '1.234,5'
        Locale.GERMANY | double     | 1234.5d   || '1.234,5'
        Locale.GERMANY | Float      | 1234.5f   || '1.234,5'
        Locale.GERMANY | float      | 1234.5f   || '1.234,5'
        Locale.GERMANY | Long       | 1234L     || '1.234'
        Locale.GERMANY | long       | 1234L     || '1.234'
        Locale.GERMANY | Integer    | 1234      || '1.234'
        Locale.GERMANY | int        | 1234      || '1.234'
        Locale.GERMANY | Short      | 1234 as short || '1.234'
        Locale.GERMANY | short      | 1234 as short || '1.234'
    }

    void 'dates and calendars have an editor, and so do subtypes'() {
        given:
        def registered = new PropertyEditorRegistrySupport()
        PropertyEditorRegistryUtils.registerCustomEditors(null, registered, Locale.US)
        def created = PropertyEditorRegistryUtils.createPropertyEditorRegistry(null, Locale.US)

        expect:
        text(created, type, value) == text(registered, type, value)
        created.findCustomEditor(type, null).getClass() == registered.findCustomEditor(type, null).getClass()

        where:
        type              | value
        Date              | DATE
        java.sql.Date     | new java.sql.Date(DATE.time)
        Calendar          | DATE
        GregorianCalendar | DATE
    }

    void 'a type without a default editor has none'() {
        given:
        def registry = PropertyEditorRegistryUtils.createPropertyEditorRegistry(null, Locale.US)

        expect:
        registry.findCustomEditor(type, null) == null

        where:
        type << [String, Boolean, Byte, Object, Number]
    }

    void 'a value is formatted by the same editor each time'() {
        given:
        def registry = PropertyEditorRegistryUtils.createPropertyEditorRegistry(null, Locale.US)
        PropertyEditor first = registry.findCustomEditor(Long, 'pages')

        expect:
        first != null
        registry.findCustomEditor(Long, 'chapters').is(first)
    }

    void 'an editor of the application replaces the default one and leaves the others'() {
        given:
        def registry = PropertyEditorRegistryUtils.createPropertyEditorRegistry(requestWith(new PropertyEditorRegistrar() {
            @Override
            void registerCustomEditors(PropertyEditorRegistry target) {
                target.registerCustomEditor(Long, new FixedEditor('type'))
                target.registerCustomEditor(Integer, 'pages', new FixedEditor('path'))
            }
        }), Locale.GERMANY)

        expect:
        text(registry, Long, 1234L) == 'type'
        text(registry, Integer, 1234, 'pages') == 'path'
        text(registry, Integer, 1234, 'chapters') == '1.234'
        text(registry, BigDecimal, 1234.5) == '1.234,5'
    }

    void 'an editor registered after a lookup replaces the default one'() {
        given:
        def registry = PropertyEditorRegistryUtils.createPropertyEditorRegistry(null, Locale.US)

        expect:
        text(registry, Long, 1234L) == '1,234'

        when:
        registry.registerCustomEditor(Long, new FixedEditor('type'))

        then:
        text(registry, Long, 1234L) == 'type'
        text(registry, Integer, 1234) == '1,234'
    }

    void 'the default editor of a type is used for a subtype before one registered later for the subtype\'s other parent'() {
        given:
        def registered = new PropertyEditorRegistrySupport()
        PropertyEditorRegistryUtils.registerCustomEditors(null, registered, Locale.US)
        def created = PropertyEditorRegistryUtils.createPropertyEditorRegistry(null, Locale.US)

        when:
        [registered, created]*.registerCustomEditor(Comparable, new FixedEditor('comparable'))

        then:
        text(created, java.sql.Date, DATE) == text(registered, java.sql.Date, DATE)
        text(created, java.sql.Date, DATE) != 'comparable'
        text(created, String, 'a') == 'comparable'
        text(registered, String, 'a') == 'comparable'
    }

    void 'the default editors are reported whether or not they were looked up'() {
        given:
        def registry = (PropertyEditorRegistrySupport) PropertyEditorRegistryUtils.createPropertyEditorRegistry(null, Locale.US)

        expect:
        registry.hasCustomEditorForElement(Long, null)
        !registry.hasCustomEditorForElement(String, null)
    }

    private static String text(PropertyEditorRegistry registry, Class<?> type, Object value, String path = null) {
        PropertyEditor editor = registry.findCustomEditor(type, path)
        editor.value = value
        editor.asText
    }

    private GrailsWebRequest requestWith(PropertyEditorRegistrar registrar) {
        def servletContext = new MockServletContext()
        def context = Stub(WebApplicationContext) {
            getBeansOfType(PropertyEditorRegistrar) >> [registrar: registrar]
        }
        servletContext.setAttribute(WebApplicationContext.ROOT_WEB_APPLICATION_CONTEXT_ATTRIBUTE, context)
        new GrailsWebRequest(new MockHttpServletRequest(servletContext), new MockHttpServletResponse(), servletContext)
    }

    private static class FixedEditor extends PropertyEditorSupport {

        private final String text

        FixedEditor(String text) {
            this.text = text
        }

        @Override
        String getAsText() {
            text
        }
    }
}
