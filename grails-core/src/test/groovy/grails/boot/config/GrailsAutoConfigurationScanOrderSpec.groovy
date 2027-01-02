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
package grails.boot.config

import org.springframework.aot.generate.ClassNameGenerator
import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.GeneratedFiles
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.context.aot.ApplicationContextAotGenerator
import org.springframework.context.support.GenericApplicationContext
import org.springframework.javapoet.ClassName
import spock.lang.Specification

import grails.boot.config.scanorder.Alpha
import grails.boot.config.scanorder.BroadScanOrderApplication
import grails.boot.config.scanorder.Bravo
import grails.boot.config.scanorder.Charlie
import grails.boot.config.scanorder.Delta
import grails.boot.config.scanorder.Echo
import grails.boot.config.scanorder.Foxtrot
import grails.boot.config.scanorder.Golf
import grails.boot.config.scanorder.Hotel
import grails.boot.config.scanorder.ScanOrderApplication
import grails.core.DefaultGrailsApplication
import grails.core.GrailsApplication

/**
 * Covers the classes an application is made of coming in the order they were found.
 *
 * <p>They were collected into a hash set, whose order follows the identity hash codes of the classes
 * and so changes from one run to the next. The code generated ahead of time writes them down in that
 * order, so two runs of the same build generated different code.</p>
 */
class GrailsAutoConfigurationScanOrderSpec extends Specification {

    /** The classes of the application's package, in the order their files sort in. */
    static final List<Class> FOUND = [Alpha, Bravo, Charlie, Delta, Echo, Foxtrot, Golf, Hotel]

    GenericApplicationContext context = new GenericApplicationContext()

    void cleanup() {
        context.close()
    }

    /** The application's own classes, leaving out any the transform registered in this JVM. */
    private static List<Class> fromTheApplication(Collection<Class> classes) {
        classes.findAll { it.package?.name == ScanOrderApplication.package.name }.toList()
    }

    void 'the classes of an application come in the order the scan found them'() {
        when:
            Collection<Class> classes = new ScanOrderApplication(applicationContext: context).classes()

        then: 'the order of the classpath and of the files in it, the same every time'
            fromTheApplication(classes) == FOUND
    }

    void 'they come in that order when scanning is not limited to the application'() {
        when:
            Collection<Class> classes = new BroadScanOrderApplication(applicationContext: context).classes()

        then:
            fromTheApplication(classes) == FOUND
    }

    void 'the code generated ahead of time writes them down in that order'() {
        given: 'an application made of the classes the scan found'
            GrailsApplication application = new DefaultGrailsApplication(
                    new ScanOrderApplication(applicationContext: context).classes() as Class[])
            context.beanFactory.registerSingleton(GrailsApplication.APPLICATION_ID, application)

        when:
            String generated = generatedSource()

        then: 'so the same build generates the same code'
            generated.contains('new Class[] {' + FOUND.collect { it.simpleName + '.class' }.join(', ') + '}')
    }

    private String generatedSource() {
        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get('com.example', 'ScanOrder')), generatedFiles)
        new ApplicationContextAotGenerator().processAheadOfTime(context, generationContext)
        generationContext.writeGeneratedContent()
        generatedFiles.getGeneratedFiles(GeneratedFiles.Kind.SOURCE)
                .keySet()
                .collect { generatedFiles.getGeneratedFileContent(GeneratedFiles.Kind.SOURCE, it) }
                .join('\n')
    }
}
