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

class AuthorControllerSpec extends Specification implements ControllerUnitTest<AuthorController> {

    void 'an author shows their books'() {
        given:
        List<Book> books = [new Book(title: 'Emma', author: 'Jane Austen', price: 7.5)]
        controller.bookService = Stub(BookService) {
            listByAuthor('Jane Austen') >> books
        }

        when:
        Map model = controller.show('Jane Austen')

        then:
        model.author == 'Jane Austen'
        model.books == books
    }
}
