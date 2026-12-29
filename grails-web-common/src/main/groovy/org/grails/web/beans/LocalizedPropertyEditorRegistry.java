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
package org.grails.web.beans;

import java.beans.PropertyEditor;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.PropertyEditorRegistry;
import org.springframework.beans.PropertyEditorRegistrySupport;
import org.springframework.beans.propertyeditors.CustomDateEditor;
import org.springframework.beans.propertyeditors.CustomNumberEditor;
import org.springframework.util.ClassUtils;

import grails.databinding.DataBinder;
import org.grails.web.binding.CompositeEditor;
import org.grails.web.binding.StructuredDateEditor;

/**
 * The registry of the property editors of one request, which creates the number and date editors of the
 * request's locale as they are looked up. A page usually formats values of one or two types, while the editors
 * of all types, with the formats they share, are among the larger allocations of rendering it.
 *
 * <p>Registering an editor first registers every default editor, so that an editor registered later replaces a
 * default one, and is found after the default ones for a subtype, as when they are all registered up front.</p>
 *
 * @since 10.0
 */
class LocalizedPropertyEditorRegistry extends PropertyEditorRegistrySupport {

    private static final String JSON_DATE_FORMAT = "yyyy-MM-dd'T'hh:mm:ss'Z'";

    /** The types with a default editor, in the order the editors are registered in. */
    private static final List<Class<?>> DEFAULT_TYPES = List.of(
            Date.class,
            BigDecimal.class, BigInteger.class,
            Double.class, double.class,
            Float.class, float.class,
            Long.class, long.class,
            Integer.class, int.class,
            Short.class, short.class,
            Calendar.class);

    private final Locale locale;
    private NumberFormat floatFormat;
    private NumberFormat integerFormat;
    private SimpleDateFormat dateFormat;
    private boolean defaultsRegistered;

    LocalizedPropertyEditorRegistry(Locale locale) {
        this.locale = locale;
    }

    /**
     * Registers the default editors of a locale with another registry.
     */
    static void registerDefaultEditors(PropertyEditorRegistry registry, Locale locale) {
        LocalizedPropertyEditorRegistry defaults = new LocalizedPropertyEditorRegistry(locale);
        for (Class<?> type : DEFAULT_TYPES) {
            registry.registerCustomEditor(type, defaults.createDefaultEditor(type));
        }
    }

    @Override
    public void registerCustomEditor(Class<?> requiredType, String propertyPath, PropertyEditor propertyEditor) {
        registerRemainingDefaults();
        super.registerCustomEditor(requiredType, propertyPath, propertyEditor);
    }

    @Override
    public PropertyEditor findCustomEditor(Class<?> requiredType, String propertyPath) {
        if (!defaultsRegistered && requiredType != null) {
            Class<?> type = defaultTypeOf(requiredType);
            if (type == null) {
                return null;
            }
            if (!super.hasCustomEditorForElement(type, null)) {
                super.registerCustomEditor(type, null, createDefaultEditor(type));
            }
        }
        return super.findCustomEditor(requiredType, propertyPath);
    }

    @Override
    public boolean hasCustomEditorForElement(Class<?> elementType, String propertyPath) {
        registerRemainingDefaults();
        return super.hasCustomEditorForElement(elementType, propertyPath);
    }

    @Override
    protected void copyCustomEditorsTo(PropertyEditorRegistry target, String nestedProperty) {
        registerRemainingDefaults();
        super.copyCustomEditorsTo(target, nestedProperty);
    }

    private void registerRemainingDefaults() {
        if (defaultsRegistered) {
            return;
        }
        defaultsRegistered = true;
        for (Class<?> type : DEFAULT_TYPES) {
            // An editor that was handed out already stays the editor of its type
            if (!super.hasCustomEditorForElement(type, null)) {
                super.registerCustomEditor(type, null, createDefaultEditor(type));
            }
        }
    }

    private static Class<?> defaultTypeOf(Class<?> requiredType) {
        for (Class<?> type : DEFAULT_TYPES) {
            if (type.isAssignableFrom(requiredType)) {
                return type;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private PropertyEditor createDefaultEditor(Class<?> type) {
        if (type == Date.class) {
            return new CompositeEditor(
                    new StructuredDateEditor(dateFormat(), true),
                    new CustomDateEditor(new SimpleDateFormat(JSON_DATE_FORMAT), true));
        }
        if (type == Calendar.class) {
            return new StructuredDateEditor(dateFormat(), true);
        }
        Class<? extends Number> numberType = (Class<? extends Number>) ClassUtils.resolvePrimitiveIfNecessary(type);
        boolean decimal = numberType == BigDecimal.class || numberType == BigInteger.class ||
                numberType == Double.class || numberType == Float.class;
        return new CustomNumberEditor(numberType, decimal ? floatFormat() : integerFormat(), true);
    }

    private NumberFormat floatFormat() {
        if (floatFormat == null) {
            floatFormat = NumberFormat.getInstance(locale);
        }
        return floatFormat;
    }

    private NumberFormat integerFormat() {
        if (integerFormat == null) {
            integerFormat = NumberFormat.getIntegerInstance(locale);
        }
        return integerFormat;
    }

    private SimpleDateFormat dateFormat() {
        if (dateFormat == null) {
            dateFormat = new SimpleDateFormat(DataBinder.DEFAULT_DATE_FORMAT, locale);
        }
        return dateFormat;
    }
}
