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

import grails.gorm.annotation.Entity

/**
 * An entity with properties stored as JSON, through which the datastores are compared beyond the behaviour chart:
 * where queries, associations, ordering, an embedded component and the storage of the values.
 *
 * @since 10.0.0
 */
@Entity
class JsonParityItem {

    String name
    String note
    Map<String, Object> attributes
    List<String> tags
    JsonParityDimensions dimensions
    JsonParityAuthor author
    JsonParityAddress address
    Long version

    static embedded = ['address']

    static mapping = {
        attributes type: 'json'
        tags type: 'json'
        dimensions type: 'json'
    }

    static constraints = {
        note nullable: true
        attributes nullable: true
        tags nullable: true
        dimensions nullable: true
        author nullable: true
        address nullable: true
    }
}
