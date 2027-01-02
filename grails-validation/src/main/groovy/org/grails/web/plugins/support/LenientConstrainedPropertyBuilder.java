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
package org.grails.web.plugins.support;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.grails.datastore.gorm.validation.constraints.builder.ConstrainedPropertyBuilder;
import org.grails.datastore.gorm.validation.constraints.eval.ConstraintsEvaluator;
import org.grails.datastore.gorm.validation.constraints.registry.ConstraintRegistry;
import org.grails.datastore.mapping.model.MappingContext;

/**
 * Reads every declaration of a {@code constraints} block for {@link BindingConstraintsEvaluator}: one it cannot apply
 * is reported, and the {@code bindable} constraint it declares is still read; a property the class does not have is
 * recorded, as an evaluation of dynamic constraints records one, rather than ending the evaluation.
 */
final class LenientConstrainedPropertyBuilder extends ConstrainedPropertyBuilder {

    private static final String BINDABLE = "bindable";

    private final Class<?> targetType;
    private final List<String> failures;

    @SuppressWarnings("rawtypes")
    LenientConstrainedPropertyBuilder(MappingContext mappingContext, ConstraintRegistry constraintRegistry, Class targetClass,
            Map<String, Object> defaultConstraints, ConstraintsEvaluator importFromEvaluator, List<String> failures) {
        super(mappingContext, constraintRegistry, targetClass, defaultConstraints, importFromEvaluator);
        this.targetType = targetClass;
        this.failures = failures;
        super.setAllowDynamic(true);
    }

    @Override
    public void setAllowDynamic(boolean allowDynamic) {
        super.setAllowDynamic(true);
    }

    @Override
    @SuppressWarnings("rawtypes")
    protected Object createNode(Object name, Map attributes) {
        String property = String.valueOf(name);
        if (!getConstrainedProperties().containsKey(property) && determinePropertyType(property) == null) {
            failures.add("No such property: " + property + " for class: " + targetType.getName());
        }
        try {
            return super.createNode(name, attributes);
        } catch (RuntimeException e) {
            failures.add(e.getMessage());
            return attributes != null && attributes.containsKey(BINDABLE) ?
                    super.createNode(name, Collections.singletonMap(BINDABLE, attributes.get(BINDABLE))) : null;
        }
    }

    @Override
    @SuppressWarnings("rawtypes")
    protected Object createNode(Object name, Map attributes, Object value) {
        try {
            return super.createNode(name, attributes, value);
        } catch (RuntimeException e) {
            failures.add(e.getMessage());
            return null;
        }
    }
}
