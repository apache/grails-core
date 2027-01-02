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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.context.support.StaticMessageSource;

import grails.gorm.validation.ConstrainedProperty;
import org.grails.datastore.gorm.validation.constraints.builder.ConstrainedPropertyBuilder;
import org.grails.datastore.gorm.validation.constraints.eval.DefaultConstraintEvaluator;
import org.grails.datastore.gorm.validation.constraints.registry.DefaultConstraintRegistry;
import org.grails.datastore.mapping.model.MappingContext;
import org.grails.datastore.mapping.model.PersistentProperty;

/**
 * Evaluates the {@code constraints} blocks of a class for data binding, which needs only what each property is
 * constrained {@code bindable}, as {@link DefaultConstraintEvaluator} evaluates them for validation, except that a
 * declaration it cannot apply does not end the evaluation: every {@code bindable} constraint a block declares is read,
 * whatever else fails. A {@code bindable} constraint is read from the block alone, so a shared constraint the
 * configuration does not define, a constraint whose value is not valid or a property the class does not have changes
 * none of them.
 *
 * <p>The constraints of a derived property, one a formula maps, are kept too: validation does not check such a
 * property, so it leaves them out, but whether a property may be bound is for the class to say whatever maps it.</p>
 *
 * <p>What failed is kept for the caller to report; an evaluation is made with one instance.</p>
 */
final class BindingConstraintsEvaluator extends DefaultConstraintEvaluator {

    private final List<String> failures = new ArrayList<>();

    BindingConstraintsEvaluator(MappingContext mappingContext, Map<String, Object> defaultConstraints) {
        super(new DefaultConstraintRegistry(new StaticMessageSource()), mappingContext, defaultConstraints);
    }

    /**
     * @return what the evaluation could not apply, as validation would report it
     */
    List<String> getFailures() {
        return failures;
    }

    /**
     * A derived property is left as the block constrains it, without the constraints every property is given by
     * default, where validation would remove it.
     */
    @Override
    protected boolean canPropertyBeConstrained(PersistentProperty property) {
        return !property.getMapping().getMappedForm().isDerived() && super.canPropertyBeConstrained(property);
    }

    @Override
    public ConstrainedPropertyBuilder newConstrainedPropertyBuilder(Class<?> theClass) {
        return new LenientConstrainedPropertyBuilder(mappingContext, constraintRegistry, theClass, defaultConstraints, this, failures);
    }

    @Override
    protected void applySharedConstraints(ConstrainedPropertyBuilder constrainedPropertyBuilder,
                                          Map<String, ConstrainedProperty> constrainedProperties) {
        for (Map.Entry<String, ConstrainedProperty> entry : constrainedProperties.entrySet()) {
            String reference = constrainedPropertyBuilder.getSharedConstraint(entry.getKey());
            if (reference == null) {
                continue;
            }
            Object shared = defaultConstraints != null ? defaultConstraints.get(reference) : null;
            if (!(shared instanceof Map)) {
                failures.add("Property [" + entry.getValue().getOwner().getName() + '.' + entry.getKey() +
                        "] references shared constraint [" + reference + ":" + shared + "], which doesn't exist!");
                continue;
            }
            for (Map.Entry<?, ?> constraint : ((Map<?, ?>) shared).entrySet()) {
                try {
                    entry.getValue().applyConstraint(String.valueOf(constraint.getKey()), constraint.getValue());
                } catch (RuntimeException e) {
                    failures.add(e.getMessage());
                }
            }
        }
    }
}
