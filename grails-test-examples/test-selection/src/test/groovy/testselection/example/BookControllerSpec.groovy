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
package testselection.example

import spock.lang.Specification

import grails.testing.web.controllers.ControllerUnitTest

/**
 * Stubs the service, so the index never sees this test execute {@link BookService}: a change to the service does not
 * select it.
 */
class BookControllerSpec extends Specification implements ControllerUnitTest<BookController> {

    void 'the index lists every book'() {
        given:
        List<Book> books = [new Book(title: 'Dune', author: 'Frank Herbert', price: 9.99)]
        controller.bookService = Stub(BookService) {
            listAll() >> books
        }

        when:
        Map model = controller.index()

        then:
        model.books == books
    }
}
