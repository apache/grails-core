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

package grails.boot.config.tools

import org.springframework.core.io.Resource
import org.springframework.core.io.support.PathMatchingResourcePatternResolver
import org.springframework.core.io.support.ResourcePatternResolver

import grails.persistence.Entity
import org.grails.scanner.app.Catalog
import org.grails.scanner.app.domain.Book
import org.grails.scanner.app.domain.nested.Chapter
import org.grails.scanner.app.services.Shelf
import org.grails.scanner.appendix.Note
import spock.lang.Specification

/**
 * Created by graemerocher on 06/10/2016.
 */
class ClassPathScannerSpec extends Specification {

    private static final String APP = 'org.grails.scanner.app'
    private static final String APP_DOMAIN = 'org.grails.scanner.app.domain'
    private static final String APP_DOMAIN_NESTED = 'org.grails.scanner.app.domain.nested'
    private static final String APP_SERVICES = 'org.grails.scanner.app.services'
    private static final String APPENDIX = 'org.grails.scanner.appendix'

    void "Test classpath scanner with package names"() {
        when:"the classpath is scanned"
        ClassPathScanner scanner = new ClassPathScanner()
        def results = scanner.scan(Application, ["grails.boot.config.tools"])

        then:"the results are correct"
        results.size() == 1
        results.contains(Foo)
        Foo.classLoader == Application.classLoader
    }

    void "Test classpath scanner with application"() {
        when:"the classpath is scanned"
        ClassPathScanner scanner = new ClassPathScanner()
        def results = scanner.scan(Application)

        then:"the results are correct"
        results.size() == 1
        results.contains(Foo)
    }

    void "each class file is read once when packages inside each other are scanned: #packageNames"() {
        given: 'a resolver that counts how often each class file it finds is read'
        CountingResolver resolver = new CountingResolver()

        when: 'the packages are scanned'
        Set<Class> found = new ClassPathScanner().scan(resolver, packageNames)

        then: 'each class file is read once'
        resolver.reads == ['Catalog.class': 1, 'CatalogHelper.class': 1, 'Book.class': 1, 'Chapter.class': 1, 'Shelf.class': 1]

        and: 'only the outermost package is searched'
        resolver.patterns == ['classpath*:org/grails/scanner/app/**/*.class']

        and: 'the classes found are those of every package named'
        found == [Catalog, Book, Chapter, Shelf] as Set

        where:
        packageNames << [
                [APP, APP_DOMAIN, APP_SERVICES],
                [APP, APP_DOMAIN, APP_DOMAIN_NESTED, APP_SERVICES],
                [APP_SERVICES, APP_DOMAIN_NESTED, APP_DOMAIN, APP],
                [APP_DOMAIN, null, APP, APP_DOMAIN, APP]
        ]
    }

    void "each class file is read once when an application is scanned relative to its class"() {
        given: 'a scanner that counts the class files it reads'
        CountingScanner scanner = new CountingScanner()

        when: 'the packages are scanned as when scanning is limited to the application'
        Set<Class> found = scanner.scan(Catalog, [APP, APP_DOMAIN, APP_DOMAIN_NESTED, APP_SERVICES])

        then:
        scanner.reads == ['Catalog.class': 1, 'CatalogHelper.class': 1, 'Book.class': 1, 'Chapter.class': 1, 'Shelf.class': 1]
        found == [Catalog, Book, Chapter, Shelf] as Set
    }

    void "packages side by side are each scanned"() {
        given:
        CountingResolver resolver = new CountingResolver()

        when:
        Set<Class> found = new ClassPathScanner().scan(resolver, [APP_DOMAIN, APP_SERVICES])

        then:
        resolver.patterns == ['classpath*:org/grails/scanner/app/domain/**/*.class',
                              'classpath*:org/grails/scanner/app/services/**/*.class']
        resolver.reads == ['Book.class': 1, 'Chapter.class': 1, 'Shelf.class': 1]
        found == [Book, Chapter, Shelf] as Set
    }

    void "a package whose name starts with the name of another package is scanned as well"() {
        given:
        CountingResolver resolver = new CountingResolver()

        when:
        Set<Class> found = new ClassPathScanner().scan(resolver, [APP, APPENDIX])

        then:
        resolver.patterns == ['classpath*:org/grails/scanner/app/**/*.class',
                              'classpath*:org/grails/scanner/appendix/**/*.class']
        found == [Catalog, Book, Chapter, Shelf, Note] as Set
    }

    void "an ignored root package does not stand in for the packages inside it"() {
        given:
        CountingResolver resolver = new CountingResolver()

        when:
        Set<Class> found = new ClassPathScanner().scan(resolver, ['org', APP_DOMAIN])

        then:
        resolver.patterns == ['classpath*:org/grails/scanner/app/domain/**/*.class']
        found == [Book, Chapter] as Set
    }

    void "the default package does not stand in for the packages inside it"() {
        given:
        CountingResolver resolver = new CountingResolver()

        when:
        Set<Class> found = new ClassPathScanner().scan(resolver, ['', APP_DOMAIN])

        then: 'the default package is searched without its sub-packages, so the other package is searched too'
        resolver.patterns == ['classpath*:*.class', 'classpath*:org/grails/scanner/app/domain/**/*.class']
        found.containsAll([Book, Chapter])
    }

    void "the package names given are left as they were"() {
        given:
        List<String> packageNames = [APP, APP_DOMAIN, APP]

        when:
        Set<Class> found = new ClassPathScanner().scan(new CountingResolver(), packageNames)

        then:
        packageNames == [APP, APP_DOMAIN, APP]
        found == [Catalog, Book, Chapter, Shelf] as Set
    }

    /**
     * Finds what a resolver of the test class path finds, recording the patterns asked for and counting how
     * often each class file found is read.
     */
    static class CountingResolver implements ResourcePatternResolver {

        final List<String> patterns = []
        final Map<String, Integer> reads = [:]

        private final ResourcePatternResolver resolver = new PathMatchingResourcePatternResolver(ClassPathScannerSpec.classLoader)

        @Override
        Resource[] getResources(String locationPattern) throws IOException {
            patterns << locationPattern
            resolver.getResources(locationPattern).collect { Resource resource -> new CountedResource(resource, reads) } as Resource[]
        }

        @Override
        Resource getResource(String location) {
            resolver.getResource(location)
        }

        @Override
        ClassLoader getClassLoader() {
            resolver.classLoader
        }
    }

    static class CountedResource implements Resource {

        @Delegate(excludes = ['getInputStream'])
        private final Resource resource

        private final Map<String, Integer> reads

        CountedResource(Resource resource, Map<String, Integer> reads) {
            this.resource = resource
            this.reads = reads
        }

        @Override
        InputStream getInputStream() throws IOException {
            reads[resource.filename] = (reads[resource.filename] ?: 0) + 1
            resource.inputStream
        }
    }

    /**
     * Counts the class files a scan reads: every file found that is not excluded is read.
     */
    static class CountingScanner extends ClassPathScanner {

        final Map<String, Integer> reads = [:]

        @Override
        protected boolean isExcluded(Resource res) {
            boolean excluded = super.isExcluded(res)
            if (!excluded) {
                reads[res.filename] = (reads[res.filename] ?: 0) + 1
            }
            excluded
        }
    }
}

class Application {

}

@Entity
class Foo {}
