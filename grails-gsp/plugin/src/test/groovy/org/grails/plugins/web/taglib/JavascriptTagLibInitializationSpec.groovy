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
package org.grails.plugins.web.taglib

import org.springframework.aot.generate.ClassNameGenerator
import org.springframework.aot.generate.DefaultGenerationContext
import org.springframework.aot.generate.GeneratedFiles
import org.springframework.aot.generate.InMemoryGeneratedFiles
import org.springframework.beans.factory.support.RootBeanDefinition
import org.springframework.context.annotation.AnnotationConfigUtils
import org.springframework.context.aot.ApplicationContextAotGenerator
import org.springframework.context.support.GenericApplicationContext
import org.springframework.javapoet.ClassName
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Covers how the Javascript tag library is initialized.
 *
 * <p>It had a {@code @PostConstruct} method of its own besides the one {@code TagLibrary} gives every
 * tag library. Spring records two such methods of one class, in the code it generates ahead of time, in
 * the order reflection lists them, which is not the same from one run to the next, so two runs of the
 * same build generated different code.</p>
 */
class JavascriptTagLibInitializationSpec extends Specification {

    GenericApplicationContext context = new GenericApplicationContext()

    void setup() {
        AnnotationConfigUtils.registerAnnotationConfigProcessors(context)
        context.registerBeanDefinition('javascriptTagLib', new RootBeanDefinition(JavascriptTagLib))
    }

    void cleanup() {
        context.close()
    }

    void 'the code generated ahead of time records one initialization method for the tag library'() {
        when:
            String generated = generatedSourceOf('JavascriptTagLib__BeanDefinitions')

        then: 'with one there is no order for two runs to disagree on'
            generated.findAll(/setInitMethodNames\([^)]*\)/) == ['setInitMethodNames("initializeTagLibrary")']
    }

    @Unroll
    void 'the tag library reads whether a resource processor is there as it is initialized (#description)'() {
        given:
            if (present) {
                context.registerBean('grailsResourceProcessor', Object)
            }

        when:
            context.refresh()

        then:
            context.getBean(JavascriptTagLib).hasResourceProcessor == present

        where:
            present | description
            true    | 'there is one'
            false   | 'there is none'
    }

    private String generatedSourceOf(String simpleName) {
        InMemoryGeneratedFiles generatedFiles = new InMemoryGeneratedFiles()
        DefaultGenerationContext generationContext = new DefaultGenerationContext(
                new ClassNameGenerator(ClassName.get('com.example', 'JavascriptTagLibInitialization')), generatedFiles)
        new ApplicationContextAotGenerator().processAheadOfTime(context, generationContext)
        generationContext.writeGeneratedContent()
        String path = generatedFiles.getGeneratedFiles(GeneratedFiles.Kind.SOURCE).keySet()
                .find { it.endsWith("/${simpleName}.java") }
        assert path != null: "no ${simpleName} was generated"
        generatedFiles.getGeneratedFileContent(GeneratedFiles.Kind.SOURCE, path)
    }
}
