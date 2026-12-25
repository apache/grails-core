/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *   https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing,
 * software distributed under the License is distributed on an
 * "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
 * KIND, either express or implied.  See the License for the
 * specific language governing permissions and limitations
 * under the License.
 */
package org.apache.grails.data.testing.tck.domains

import grails.persistence.Entity

/**
 * A language narrowed to a country, both optional, whose mapping selects the value reading. Its subclass
 * {@link UniqueNullKeyInheritedSkip} inherits the constraint and maps another reading.
 */
@Entity
class UniqueNullKeyInherited implements Serializable {

    Long id
    Long version
    String language
    String country

    static constraints = {
        language(nullable: true, unique: 'country')
        country(nullable: true)
    }

    static mapping = {
        uniqueNulls 'value'
    }
}
