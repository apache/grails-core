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

package grails.validation

import groovy.transform.CompileStatic

import org.springframework.validation.Errors

import grails.gorm.validation.ConstrainedProperty
import grails.gorm.validation.Constraint
import grails.gorm.validation.DefaultConstrainedProperty
import grails.gorm.validation.DisplayType

/**
 * Bridge from the old API to the new
 *
 * @author Graeme Rocher
 * @since 6.1
 *
 */
@CompileStatic
class ConstrainedDelegate implements Constrained, ConstrainedProperty {

    private volatile ConstrainedProperty property

    /** Whether {@link #property} is also used by others, and so has to be copied before it can change */
    private volatile boolean shared

    ConstrainedDelegate(ConstrainedProperty property) {
        this(property, false)
    }

    private ConstrainedDelegate(ConstrainedProperty property, boolean shared) {
        this.property = property
        this.shared = shared
    }

    /**
     * Creates a delegate to a constrained property that others use too, and which the delegate never changes. The
     * delegate reads from and validates with the shared property until {@link #applyConstraint} is called, or
     * something is asked for through which the property could be changed: the property itself, its applied
     * constraints or its {@code inList}. From then on it uses a copy of its own.
     *
     * @param property The shared property
     * @return The delegate
     * @since 10.0
     */
    static ConstrainedDelegate copyOnWrite(DefaultConstrainedProperty property) {
        return new ConstrainedDelegate(property, true)
    }

    /**
     * @return The property this delegates to, which is safe to change
     */
    ConstrainedProperty getProperty() {
        return ownProperty()
    }

    private ConstrainedProperty ownProperty() {
        if (shared) {
            synchronized (this) {
                if (shared) {
                    property = ((DefaultConstrainedProperty) property).copy()
                    shared = false
                }
            }
        }
        return property
    }

    /**
     * @return Returns the appliedConstraints.
     */
    Collection<Constraint> getAppliedConstraints() {
        return ownProperty().getAppliedConstraints()
    }

    @Override
    String getPropertyName() {
        return property.getPropertyName()
    }

    @Override
    grails.gorm.validation.Constraint getAppliedConstraint(String name) {
        return ownProperty().getAppliedConstraint(name)
    }

    @Override
    void validate(Object target, Object propertyValue, Errors errors) {
        property.validate(target, propertyValue, errors)
    }

    @Override
    String getWidget() {
        return property.getWidget()
    }

    @Override
    boolean hasAppliedConstraint(String constraintName) {
        return property.hasAppliedConstraint(constraintName)
    }

    @Override
    Class<?> getPropertyType() {
        return property.getPropertyType()
    }

    @Override
    Comparable getMax() {
        return property.getMax()
    }

    @Override
    Comparable getMin() {
        return property.getMin()
    }

    @Override
    List getInList() {
        if (!shared) {
            return property.getInList()
        }
        // without an inList there is nothing the caller could change, so the property can stay shared
        return property.getInList() == null ? null : ownProperty().getInList()
    }

    @Override
    Range getRange() {
        return property.getRange()
    }

    @Override
    Integer getScale() {
        return property.getScale()
    }

    @Override
    Range getSize() {
        return property.getSize()
    }

    @Override
    boolean isBlank() {
        return property.isBlank()
    }

    @Override
    boolean isEmail() {
        return property.isEmail()
    }

    @Override
    boolean isCreditCard() {
        return property.isCreditCard()
    }

    @Override
    String getMatches() {
        return property.getMatches()
    }

    @Override
    Object getNotEqual() {
        return property.getNotEqual()
    }

    @Override
    Integer getMaxSize() {
        return property.getMaxSize()
    }

    @Override
    Integer getMinSize() {
        return property.getMinSize()
    }

    @Override
    boolean isNullable() {
        return property.isNullable()
    }

    @Override
    boolean isUrl() {
        return property.isUrl()
    }

    @Deprecated(since = '7.1')
    @Override
    boolean isDisplay() {
        return property.isDisplay()
    }

    @Override
    DisplayType getDisplayType() {
        return property.getDisplayType()
    }

    @Override
    boolean isEditable() {
        return property.isEditable()
    }

    @Override
    int getOrder() {
        return property.getOrder()
    }

    @Override
    String getFormat() {
        return property.getFormat()
    }

    @Override
    boolean isPassword() {
        return property.isPassword()
    }

    @Override
    boolean supportsContraint(String constraintName) {
        return property.supportsContraint(constraintName)
    }

    @Override
    void applyConstraint(String constraintName, Object constrainingValue) {
        ownProperty().applyConstraint(constraintName, constrainingValue)
    }

    @Override
    Class getOwner() {
        return property.getOwner()
    }

}
