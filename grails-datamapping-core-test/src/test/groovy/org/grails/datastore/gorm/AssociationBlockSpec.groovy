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
package org.grails.datastore.gorm

import grails.persistence.Entity
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

class AssociationBlockSpec extends GrailsDataTckSpec {

    @Override
    void setupSpec() {
        manager.domainClasses.addAll([AssociationBlockShelf, AssociationBlockBook])
    }

    private void seed() {
        def first = new AssociationBlockShelf(label: 's1', main: new AssociationBlockBook(title: 'a').save(failOnError: true))
        first.addToBooks(new AssociationBlockBook(title: 'b'))
        first.save(failOnError: true)
        new AssociationBlockShelf(label: 's2').save(flush: true, failOnError: true)
        manager.session.clear()
    }

    void "a block on a to-one association finds the owner of the matching entity"() {
        given:
        seed()

        expect:
        AssociationBlockShelf.createCriteria().list { main { eq('title', 'a') } }*.label == ['s1']
        AssociationBlockShelf.createCriteria().list { main { eq('title', 'b') } } == []
    }

    void "a block on a to-many association finds the owner of any matching entity"() {
        given:
        seed()

        expect:
        AssociationBlockShelf.createCriteria().list { books { ilike('title', 'B%') } }*.label == ['s1']
        AssociationBlockShelf.createCriteria().list { books { eq('title', 'a') } } == []
    }
}

@Entity
class AssociationBlockShelf {
    String label
    AssociationBlockBook main
    Set books

    static hasMany = [books: AssociationBlockBook]

    static constraints = {
        main nullable: true
    }
}

@Entity
class AssociationBlockBook {
    String title
}
