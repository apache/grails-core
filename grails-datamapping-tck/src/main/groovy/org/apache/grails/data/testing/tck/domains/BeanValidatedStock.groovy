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
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min

/**
 * An entity whose {@code Long} properties have a bound annotation next to a range of the constraints block with
 * {@code Integer} endpoints.
 */
@Entity
class BeanValidatedStock implements Serializable {

    Long id
    Long version

    @Min(1L)
    Long quantity

    @Max(9L)
    Long capacity

    static constraints = {
        quantity(range: 0..10)
        capacity(range: 0..10)
    }
}
