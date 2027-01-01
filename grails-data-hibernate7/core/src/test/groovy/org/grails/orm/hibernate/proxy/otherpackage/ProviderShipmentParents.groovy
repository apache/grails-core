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
package org.grails.orm.hibernate.proxy.otherpackage

import groovy.transform.PackageScope
import jakarta.persistence.MappedSuperclass

/**
 * Superclasses for entities of another package, which cannot access everything their properties are made of.
 */
abstract class ProviderShipmentParent {
    Carrier carrier

    void sendWith(String name) {
        carrier = Carrier.valueOf(name)
    }

    String carrierName() {
        carrier?.name()
    }
}

@MappedSuperclass
abstract class ProviderMappedShipmentParent {
    protected Carrier carrier

    void sendWith(String name) {
        carrier = Carrier.valueOf(name)
    }

    String carrierName() {
        carrier?.name()
    }
}

@PackageScope
abstract class ProviderHiddenShipmentParent {
    String carrier

    void sendWith(String name) {
        carrier = name
    }

    String carrierName() {
        carrier
    }
}

abstract class ProviderVisibleShipmentParent extends ProviderHiddenShipmentParent {
}

abstract class ProviderAccessibilityParent extends ProviderVisibleShipmentParent {
    Carrier inaccessibleType
    Carrier[][] inaccessibleArray
    Depot.Zone publicTypeOfHiddenClass
    protected Carrier inaccessibleFieldType
    protected String protectedField
    private Carrier inaccessibleProtectedType
    private String guarded
    private String partly
    private String divided

    protected Carrier getInaccessibleProtectedType() { inaccessibleProtectedType }

    protected void setInaccessibleProtectedType(Carrier value) { inaccessibleProtectedType = value }

    protected String getProtectedAccessors() { guarded }

    protected void setProtectedAccessors(String value) { guarded = value }

    String getProtectedSetter() { partly }

    protected void setProtectedSetter(String value) { partly = value }

    protected String getDividedAccessors() { divided }

    protected void setDividedAccessors(String value) { divided = value }

    static Object valueFor(String property) {
        switch (property) {
            case ['inaccessibleType', 'inaccessibleFieldType', 'inaccessibleProtectedType']: return Carrier.RAIL
            case 'inaccessibleArray': return [[Carrier.RAIL] as Carrier[]] as Carrier[][]
            case 'publicTypeOfHiddenClass': return Depot.Zone.NORTH
            default: return 'value'
        }
    }
}

@PackageScope
enum Carrier {
    ROAD, RAIL
}

@PackageScope
class Depot {

    static enum Zone {
        NORTH, SOUTH
    }
}
