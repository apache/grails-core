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
package org.grails.datastore.gorm.query

import spock.lang.Issue
import spock.lang.Specification

class AbstractResultListSpec extends Specification {

    @Issue('https://github.com/apache/grails-core/issues/17568')
    void 'get returns the requested row before the result list is initialized'() {
        given:
        TrackingIterator cursor = new TrackingIterator(['ann', 'bob', 'cat'])
        AbstractResultList results = new TestResultList(cursor)

        expect:
        results.get(1) == 'bob'
        cursor.nextCalls == 2
    }

    private static class TestResultList extends AbstractResultList {

        TestResultList(Iterator<Object> cursor) {
            super(0, cursor)
        }

        @Override
        protected Object nextDecoded() {
            cursor.next()
        }

        @Override
        void close() {
        }
    }

    private static class TrackingIterator implements Iterator<Object> {

        private final Iterator<Object> delegate
        int nextCalls

        TrackingIterator(List<Object> values) {
            delegate = values.iterator()
        }

        @Override
        boolean hasNext() {
            delegate.hasNext()
        }

        @Override
        Object next() {
            nextCalls++
            delegate.next()
        }
    }
}