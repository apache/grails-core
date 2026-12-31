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

package org.apache.grails.data.testing.tck.domains

import grails.persistence.Entity
import jakarta.validation.constraints.NotNull

/**
 * An entity whose getters give another value than the one it holds: a blank code is read as null, and a null
 * label as a default, which the {@code validator} of the constraints block does not expect.
 */
@Entity
class BeanValidatedVoucher implements Serializable {

    Long id
    Long version

    @NotNull
    String code

    @NotNull
    String label

    static constraints = {
        code(nullable: false, blank: false)
        label(nullable: false, validator: { String value -> value.length() > 1 })
    }

    String getCode() {
        return code?.trim() ?: null
    }

    String getLabel() {
        return label ?: 'x'
    }
}
