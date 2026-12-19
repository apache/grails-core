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
package grails.gorm.tests

import spock.lang.Issue
import spock.lang.Unroll

import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec

/**
 * Merging a detached instance writes what the detached instance holds whatever state the managed copy of the same row is in:
 * clean, marked dirty as a whole, or carrying a change of its own. A change made inside a value, such as the time of a date, is
 * seen by no one unless a copy is marked dirty as a whole, so the rows that carry one run over a copy that is.
 */
@Issue('https://github.com/apache/grails-core/issues/14354')
class MergeManagedStateSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    private static final long DAY = 86400000L
    private static final Date JANUARY_FIRST = new Date(1767225600000L)

    void setupSpec() {
        manager.domainClasses.addAll([MergeStateDynamic, MergeStateStatic])
    }

    @Unroll
    void 'merge of a detached #entity.simpleName with #change over a managed copy that is #managed stores what the detached one holds, flush #flush'() {
        given:
        Long id = entity.newInstance(title: 'old', dueDate: new Date(JANUARY_FIRST.time)).save(flush: true).id
        manager.session.clear()

        and: 'a detached copy and a managed copy of the same row'
        def detached = entity.get(id)
        detached.discard()
        def managedCopy = entity.get(id)
        if (managed == 'marked dirty as a whole') {
            managedCopy.markDirty()
        } else if (managed == 'changed on its own') {
            managedCopy.title = 'managed'
        }

        when:
        if (change != 'a title') {
            detached.dueDate.setTime(detached.dueDate.time + DAY)
        }
        if (change != 'an in-place date') {
            detached.title = 'new'
        }
        detached.merge(flush: flush)
        if (!flush) {
            manager.session.flush()
        }
        manager.session.clear()
        def stored = entity.get(id)

        then:
        stored.title == (change == 'an in-place date' ? 'old' : 'new')
        stored.dueDate.time == JANUARY_FIRST.time + (change == 'a title' ? 0 : DAY)

        where:
        [entity, managed, change, flush] << [
                [MergeStateDynamic, MergeStateStatic],
                ['clean', 'marked dirty as a whole', 'changed on its own'],
                ['a title', 'an in-place date', 'a title and an in-place date'],
                [true, false]
        ].combinations().findAll { List row -> row[2] == 'a title' || row[1] == 'marked dirty as a whole' }
    }
}

@Entity
class MergeStateDynamic {
    String title
    Date dueDate

    static mapping = {
        dynamicUpdate true
    }
}

@Entity
class MergeStateStatic {
    String title
    Date dueDate
}
