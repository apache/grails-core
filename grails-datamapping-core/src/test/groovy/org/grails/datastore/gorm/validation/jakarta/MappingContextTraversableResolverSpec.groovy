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
package org.grails.datastore.gorm.validation.jakarta

import grails.gorm.annotation.Entity
import org.grails.datastore.mapping.core.Session
import org.grails.datastore.mapping.keyvalue.mapping.config.KeyValueMappingContext
import org.grails.datastore.mapping.model.MappingContext
import org.grails.datastore.mapping.model.types.Basic
import spock.lang.Specification

import jakarta.validation.ElementKind
import jakarta.validation.Path
import jakarta.validation.Validation
import jakarta.validation.ValidationException
import jakarta.validation.constraints.AssertTrue
import java.lang.annotation.ElementType

/**
 * Created by graemerocher on 14/02/2017.
 */
class MappingContextTraversableResolverSpec extends Specification {

    void "test isReachable for initialized entity"() {
        given:
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()

        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)

        Book book = new Book(author: new Author(name: "Stephen King"), title: "The Stand")
        Path.Node node = Mock(Path.Node)
        node.getName() >> "author"
        Path path = Mock(Path)

        expect:
        resolver.isReachable(book, node, Book, path, ElementType.TYPE)
    }

    void "test isReachable for a null property value"() {
        given:
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()
        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)
        Book book = new Book(title: "The Stand")
        Path.Node node = Mock(Path.Node)
        node.getName() >> "author"
        Path path = Mock(Path)

        expect: "a null value has to be reachable for @NotNull to report it"
        resolver.isReachable(book, node, Book, path, ElementType.FIELD)
    }

    void 'Bean Validation reads a computed getter once and reports a failure to read it'() {
        given:
        def factory = Validation.buildDefaultValidatorFactory()
        def resolver = new MappingContextTraversableResolver(new KeyValueMappingContext('test'))
        def validator = factory.usingContext().traversableResolver(resolver).validator
        def interval = new Interval(start: 2, end: 1)

        expect:
        validator.validate(interval)*.propertyPath*.toString() == ['consistent']
        interval.reads == 1

        when:
        interval.start = null
        validator.validate(interval)

        then:
        thrown(ValidationException)
        interval.reads == 2

        cleanup:
        factory?.close()
    }

    private static class Interval {
        Integer start
        Integer end
        int reads

        @AssertTrue
        boolean isConsistent() {
            reads++
            if (start == null) {
                throw new IllegalStateException('Missing start')
            }
            start <= end
        }
    }

    void "test isReachable for a node without a property name"() {
        given:
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()
        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)
        Book book = new Book(title: "The Stand")
        Path.Node node = Mock(Path.Node)
        node.getName() >> null
        Path path = Mock(Path)

        expect: "there is nothing to read, so the node is reachable"
        resolver.isReachable(book, node, Book, path, ElementType.TYPE)
    }

    void "test isReachable for proxy entity"() {
        given:
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()

        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)
        def session = Mock(Session)
        session.getMappingContext() >> mappingContext

        Book book = mappingContext.proxyFactory.createProxy(session, Book, 1L)
        Path.Node node = Mock(Path.Node)
        node.getName() >> "author"
        Path path = Mock(Path)

        expect:
        !resolver.isReachable(book, node, Book, path, ElementType.TYPE)
    }

    void "test isReachable for proxy association"() {
        given:
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()

        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)
        def session = Mock(Session)
        session.getMappingContext() >> mappingContext

        Book book = new Book()
        book.author = mappingContext.proxyFactory.createProxy(session, Author, 1L)
        Path.Node node = Mock(Path.Node)
        node.getName() >> "author"
        Path path = Mock(Path)

        expect:
        !resolver.isReachable(book, node, Book, path, ElementType.TYPE)
    }

    void "test isCascadeable for initialized entity non-owning side"() {
        given:
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()

        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)

        def author = new Author(name: "Stephen King")
        Book book = new Book(author: author, title: "The Stand")
        author.books = new HashSet<>()
        author.books.add(book)

        Path.Node node = Mock(Path.Node)
        node.getName() >> "author"
        Path path = Mock(Path)
        path.iterator() >> [node].iterator()

        expect: "Should not cascade to non-owning side"
        !resolver.isCascadable(book, node, Book, path, ElementType.TYPE)
    }

    void "test isCascadeable returns false for a persistent association of the root bean when CASCADE_VALIDATION is explicitly disabled"() {
        given: "the owning-side scenario that would otherwise cascade, on the root bean, whose path has no node"
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()

        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)

        def author = new Author(name: "Stephen King")
        Book book = new Book(author: author, title: "The Stand")
        author.books = new HashSet<>()
        author.books.add(book)

        Path.Node node = Mock(Path.Node)
        node.getName() >> "books"
        Path path = Mock(Path)
        path.iterator() >> [].iterator()

        when:
        GormValidatorAdapter.CASCADE_VALIDATION.set(Boolean.FALSE)

        then: "cascading is short-circuited regardless of the owning-side/association state, the GORM validator cascading to the association"
        !resolver.isCascadable(author, node, Author, path, ElementType.TYPE)

        cleanup:
        GormValidatorAdapter.CASCADE_VALIDATION.remove()
    }

    void "test isCascadeable returns false for a persistent association of the root bean given as a nameless bean node when CASCADE_VALIDATION is explicitly disabled"() {
        given: "the root bean, whose path Hibernate Validator 9 gives as its own node, a bean node without a name"
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()

        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)

        def author = new Author(name: "Stephen King")
        author.books = new HashSet<>()
        author.books.add(new Book(author: author, title: "The Stand"))

        Path.Node rootNode = Mock(Path.Node)
        rootNode.getName() >> null
        rootNode.getKind() >> ElementKind.BEAN
        Path.Node node = Mock(Path.Node)
        node.getName() >> "books"
        Path path = Mock(Path)
        path.iterator() >> [rootNode].iterator()

        when:
        GormValidatorAdapter.CASCADE_VALIDATION.set(Boolean.FALSE)

        then: "the path names no property, so the bean is the root bean, whose associations the GORM validator cascades to"
        !resolver.isCascadable(author, node, Author, path, ElementType.TYPE)

        cleanup:
        GormValidatorAdapter.CASCADE_VALIDATION.remove()
    }

    void "test isCascadeable returns true for a persistent association of a bean the provider reached when CASCADE_VALIDATION is explicitly disabled"() {
        given: "an author the provider reached through a transient property of the root bean, whose path has that node"
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()

        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)

        def author = new Author(name: "Stephen King")
        author.books = new HashSet<>()
        author.books.add(new Book(author: author, title: "The Stand"))

        Path.Node reachedThrough = Mock(Path.Node)
        reachedThrough.getName() >> "featuredAuthor"
        Path.Node node = Mock(Path.Node)
        node.getName() >> "books"
        Path path = Mock(Path)
        path.iterator() >> [reachedThrough].iterator()

        when:
        GormValidatorAdapter.CASCADE_VALIDATION.set(Boolean.FALSE)

        then: "the GORM validator does not reach the author, so the provider cascades to its association"
        resolver.isCascadable(author, node, Book, path, ElementType.TYPE)

        cleanup:
        GormValidatorAdapter.CASCADE_VALIDATION.remove()
    }

    void "test isCascadeable returns true for a property that is not a persistent association when CASCADE_VALIDATION is explicitly disabled"() {
        given: "a transient property of an entity, and a property of an object that is no entity"
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()
        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)
        Book book = new Book(title: "The Stand", blurb: new Blurb(text: "A novel"))
        Path.Node transientNode = Mock(Path.Node)
        transientNode.getName() >> "blurb"
        Path.Node otherNode = Mock(Path.Node)
        otherNode.getName() >> "text"
        Path path = Mock(Path)

        when:
        GormValidatorAdapter.CASCADE_VALIDATION.set(Boolean.FALSE)

        then: "the GORM validator does not cascade to them, so Bean Validation does"
        resolver.isCascadable(book, transientNode, Book, path, ElementType.FIELD)
        resolver.isCascadable(book.blurb, otherNode, Book, path, ElementType.FIELD)

        cleanup:
        GormValidatorAdapter.CASCADE_VALIDATION.remove()
    }

    void "test isCascadeable returns true for a basic collection of the root bean when CASCADE_VALIDATION is explicitly disabled"() {
        given: "a basic collection, a persistent association without an associated entity, of the root bean"
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Reader)
        mappingContext.initialize()
        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)
        Reader reader = new Reader(name: "Annie Wilkes", genres: [Genre.HORROR] as Set)
        Path.Node node = Mock(Path.Node)
        node.getName() >> "genres"
        Path path = Mock(Path)
        path.iterator() >> [].iterator()

        expect:
        mappingContext.getPersistentEntity(Reader.name).getPropertyByName("genres") instanceof Basic

        when:
        GormValidatorAdapter.CASCADE_VALIDATION.set(Boolean.FALSE)

        then: "the GORM validator has no entity to validate the elements with, so Bean Validation cascades to them"
        resolver.isCascadable(reader, node, Reader, path, ElementType.FIELD)

        cleanup:
        GormValidatorAdapter.CASCADE_VALIDATION.remove()
    }

    void "test isCascadeable for initialized entity owning side"() {
        given:
        MappingContext mappingContext = new KeyValueMappingContext("test")
        mappingContext.addPersistentEntities(Book, Author)
        mappingContext.initialize()

        MappingContextTraversableResolver resolver = new MappingContextTraversableResolver(mappingContext)

        def author = new Author(name: "Stephen King")
        Book book = new Book(author: author, title: "The Stand")
        author.books = new HashSet<>()
        author.books.add(book)

        Path.Node node = Mock(Path.Node)
        node.getName() >> "books"
        Path path = Mock(Path)
        path.iterator() >> [node].iterator()

        expect: "Should not cascade to non-owning side"
        resolver.isCascadable(author, node, Author, path, ElementType.TYPE)
    }
}

@Entity
class Book {
    String title
    Author author
    Blurb blurb

    static belongsTo = [author:Author]
    static transients = ['blurb']
}

class Blurb {
    String text
}

@Entity
class Author {
    String name

    static hasMany = [books:Book]
}

@Entity
class Reader {
    String name
    Set<Genre> genres

    static hasMany = [genres: Genre]
}

enum Genre {
    HORROR, FANTASY
}
