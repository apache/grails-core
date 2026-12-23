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
 * The root entity of the criteria grid. Each property is one kind of property for a criteria: a plain value that is
 * always there ({@code name}), a plain value that may be null ({@code age}), the identifier, an association that may be
 * empty ({@code team}) and an embedded value that may be absent ({@code address}).
 */
@Entity
class GridMember implements Serializable {

    Long id
    Long version
    String name
    Integer age
    GridTeam team
    GridAddress address

    static embedded = ['address']

    static constraints = {
        age nullable: true
        team nullable: true
        address nullable: true
    }
}
