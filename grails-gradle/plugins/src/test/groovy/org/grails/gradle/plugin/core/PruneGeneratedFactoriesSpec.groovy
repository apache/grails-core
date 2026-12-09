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
package org.grails.gradle.plugin.core

import org.gradle.api.Action
import org.gradle.api.Project
import org.gradle.api.Task
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.compile.AbstractCompile
import org.gradle.api.tasks.compile.GroovyCompile
import org.gradle.testfixtures.ProjectBuilder
import spock.lang.Specification
import spock.lang.TempDir

class PruneGeneratedFactoriesSpec extends Specification {

    private static final String HAND_AUTHORED = 'src/main/resources/META-INF/grails.factories'

    @TempDir
    File projectDir

    Project project
    GroovyCompile compileGroovy
    File classesDirectory
    File generated

    def setup() {
        project = ProjectBuilder.builder().withProjectDir(projectDir).build()
        classesDirectory = new File(projectDir, 'build/classes/groovy/main')
        compileGroovy = project.tasks.register('compileGroovy', GroovyCompile) { GroovyCompile task ->
            task.destinationDirectory.set(classesDirectory)
        }.get()
        generated = new File(classesDirectory, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION)
    }

    void 'an entry whose class is gone is dropped, and the others are kept'() {
        given:
        compiled('example.KeepHandler', 'example.Outer$NestedHandler', 'example.KeepInjector')
        write(generated, 'grails.core.ArtefactHandler=example.GoneHandler,example.KeepHandler,example.Outer$NestedHandler\n' +
                'grails.compiler.traits.TraitInjector=example.KeepInjector\n')

        when:
        prune()

        then:
        load(generated) == [
                'grails.core.ArtefactHandler'          : 'example.KeepHandler,example.Outer$NestedHandler',
                'grails.compiler.traits.TraitInjector': 'example.KeepInjector',
        ]
        !generated.text.contains('#Mon') && generated.readLines().first() == '#Grails Factories File'
    }

    void 'an entry the hand-authored file declares is kept although no class of this project backs it'() {
        given:
        write(new File(projectDir, HAND_AUTHORED), 'grails.core.ArtefactHandler=elsewhere.JarHandler\n')
        write(generated, 'grails.core.ArtefactHandler=elsewhere.JarHandler,example.GoneHandler\n')

        when:
        prune()

        then:
        load(generated) == ['grails.core.ArtefactHandler': 'elsewhere.JarHandler']
    }

    void 'a type left with no entries is removed, and the file once none are left'() {
        given:
        compiled('example.KeepHandler')
        write(generated, 'grails.core.ArtefactHandler=example.KeepHandler\ngrails.compiler.traits.TraitInjector=example.GoneInjector\n')

        when:
        prune()

        then:
        load(generated) == ['grails.core.ArtefactHandler': 'example.KeepHandler']

        when:
        new File(classesDirectory, 'example/KeepHandler.class').delete()
        prune()

        then:
        !generated.exists()
    }

    void 'a file with nothing to drop is not rewritten'() {
        given:
        compiled('example.KeepHandler')
        String text = 'grails.core.ArtefactHandler=example.KeepHandler\n'
        write(generated, text)

        when:
        prune()

        then:
        generated.text == text
    }

    void 'registering twice adds the action once'() {
        given:
        int before = compileGroovy.actions.size()

        when:
        2.times {
            PruneGeneratedFactories.register(project, compileGroovy, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION, [HAND_AUTHORED])
        }

        then:
        compileGroovy.actions.size() == before + 1
    }

    void 'registered action executes against a non-AbstractCompile task without casting'() {
        given:
        compiled('example.KeepHandler')
        write(generated, 'grails.core.ArtefactHandler=example.GoneHandler,example.KeepHandler\n')
        Task otherTask = project.tasks.register('compileIncrementalGroovy').get()

        when: 'the action registered on compileGroovy is forwarded to a plain DefaultTask'
        PruneGeneratedFactories.register(project, compileGroovy, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION, [HAND_AUTHORED])
        compileGroovy.actions.last().execute(otherTask)

        then:
        load(generated) == ['grails.core.ArtefactHandler': 'example.KeepHandler']
    }

    void 'forwarded action prunes the running AbstractCompile task destination rather than the source task'() {
        given: 'a source compileGroovy task with its own stale factories file'
        String sourceText = 'grails.core.ArtefactHandler=example.SourceGoneHandler\n'
        write(generated, sourceText)

        and: 'a second GroovyCompile task with a different destination directory'
        File otherClassesDirectory = new File(projectDir, 'build/classes/groovy/other')
        GroovyCompile otherCompile = project.tasks.register('compileOtherGroovy', GroovyCompile) { GroovyCompile task ->
            task.destinationDirectory.set(otherClassesDirectory)
        }.get()
        write(new File(otherClassesDirectory, 'example/OtherKeepHandler.class'), '')
        File otherGenerated = new File(otherClassesDirectory, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION)
        write(otherGenerated, 'grails.core.ArtefactHandler=example.OtherGoneHandler,example.OtherKeepHandler\n')

        when: 'the action registered on compileGroovy is forwarded to the other GroovyCompile task'
        PruneGeneratedFactories.register(project, compileGroovy, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION, [HAND_AUTHORED])
        compileGroovy.actions.last().execute(otherCompile)

        then: 'the running task destination is pruned and the source task destination is untouched'
        load(otherGenerated) == ['grails.core.ArtefactHandler': 'example.OtherKeepHandler']
        generated.exists()
        generated.text == sourceText
    }

    void 'forwarded action falls back to the registering task destination when the running AbstractCompile task has none'() {
        given:
        compiled('example.KeepHandler')
        write(generated, 'grails.core.ArtefactHandler=example.GoneHandler,example.KeepHandler\n')
        GroovyCompile unset = project.tasks.register('compileUnsetGroovy', GroovyCompile).get()
        assert !unset.destinationDirectory.present

        when: 'the action registered on compileGroovy is forwarded to a GroovyCompile task with no destination'
        PruneGeneratedFactories.register(project, compileGroovy, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION, [HAND_AUTHORED])
        compileGroovy.actions.last().execute(unset)

        then:
        load(generated) == ['grails.core.ArtefactHandler': 'example.KeepHandler']
    }

    void 'forwarded action falls back to the registering task destination when the running AbstractCompile task gives no destination property'() {
        given:
        compiled('example.KeepHandler')
        write(generated, 'grails.core.ArtefactHandler=example.GoneHandler,example.KeepHandler\n')
        AbstractCompile noProperty = project.tasks.register('compileNoPropertyGroovy', NoDestinationPropertyCompile).get()
        assert noProperty.destinationDirectory == null

        when: 'the action registered on compileGroovy is forwarded to a compile task whose destination property is null'
        PruneGeneratedFactories.register(project, compileGroovy, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION, [HAND_AUTHORED])
        compileGroovy.actions.last().execute(noProperty)

        then:
        load(generated) == ['grails.core.ArtefactHandler': 'example.KeepHandler']
    }

    void 'an action registered on a compile task with no destination property leaves it alone'() {
        given:
        AbstractCompile noProperty = project.tasks.register('compileNoPropertyGroovy', NoDestinationPropertyCompile).get()
        assert noProperty.destinationDirectory == null

        when:
        PruneGeneratedFactories.register(project, noProperty, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION, [HAND_AUTHORED])
        noProperty.actions.last().execute(noProperty)

        then:
        noExceptionThrown()
    }

    void 'two-argument constructor leaves an AbstractCompile task with no destination alone'() {
        given:
        GroovyCompile unset = project.tasks.register('compileUnsetGroovy', GroovyCompile).get()
        assert !unset.destinationDirectory.present
        Action<Task> action = new PruneGeneratedFactories(PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION,
                [new File(projectDir, HAND_AUTHORED)])

        when:
        action.execute(unset)

        then:
        noExceptionThrown()
    }

    void 'an explicitly supplied destination is used when an AbstractCompile task runs the action'() {
        given: 'a stale entry in compileGroovy destination that must be left alone'
        String compileGroovyText = 'grails.core.ArtefactHandler=example.SourceGoneHandler\n'
        write(generated, compileGroovyText)

        and: 'a directory of its own with a stale entry'
        File suppliedDirectory = new File(projectDir, 'build/supplied')
        write(new File(suppliedDirectory, 'example/SuppliedKeepHandler.class'), '')
        File suppliedGenerated = new File(suppliedDirectory, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION)
        write(suppliedGenerated, 'grails.core.ArtefactHandler=example.SuppliedGoneHandler,example.SuppliedKeepHandler\n')
        Action<Task> action = new PruneGeneratedFactories(PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION,
                [new File(projectDir, HAND_AUTHORED)], project.objects.directoryProperty().fileValue(suppliedDirectory))

        when:
        action.execute(compileGroovy)

        then:
        load(suppliedGenerated) == ['grails.core.ArtefactHandler': 'example.SuppliedKeepHandler']
        generated.text == compileGroovyText
    }

    void 'an explicitly supplied destination is used when a non-AbstractCompile task runs the action'() {
        given:
        File suppliedDirectory = new File(projectDir, 'build/supplied')
        write(new File(suppliedDirectory, 'example/SuppliedKeepHandler.class'), '')
        File suppliedGenerated = new File(suppliedDirectory, PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION)
        write(suppliedGenerated, 'grails.core.ArtefactHandler=example.SuppliedGoneHandler,example.SuppliedKeepHandler\n')
        Action<Task> action = new PruneGeneratedFactories(PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION,
                [new File(projectDir, HAND_AUTHORED)], project.objects.directoryProperty().fileValue(suppliedDirectory))

        when:
        action.execute(project.tasks.register('plainTask').get())

        then:
        load(suppliedGenerated) == ['grails.core.ArtefactHandler': 'example.SuppliedKeepHandler']
    }

    void 'a supplied destination with no value falls back to the running AbstractCompile task'() {
        given:
        compiled('example.KeepHandler')
        write(generated, 'grails.core.ArtefactHandler=example.GoneHandler,example.KeepHandler\n')
        Action<Task> action = new PruneGeneratedFactories(PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION,
                [new File(projectDir, HAND_AUTHORED)], project.objects.directoryProperty())

        when:
        action.execute(compileGroovy)

        then:
        load(generated) == ['grails.core.ArtefactHandler': 'example.KeepHandler']
    }

    void 'a supplied destination with no value leaves a non-AbstractCompile task alone'() {
        given:
        compiled('example.KeepHandler')
        String text = 'grails.core.ArtefactHandler=example.GoneHandler,example.KeepHandler\n'
        write(generated, text)
        Action<Task> action = new PruneGeneratedFactories(PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION,
                [new File(projectDir, HAND_AUTHORED)], project.objects.directoryProperty())

        when:
        action.execute(project.tasks.register('plainTask').get())

        then:
        noExceptionThrown()
        generated.text == text
    }

    void 'two-argument constructor ignores a non-AbstractCompile task without throwing'() {
        given:
        Task otherTask = project.tasks.register('plainTask').get()
        Action<Task> action = new PruneGeneratedFactories(PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION,
                [new File(projectDir, HAND_AUTHORED)])

        when:
        action.execute(otherTask)

        then:
        noExceptionThrown()
    }

    /** A compile task whose destination property is null, as a subclass or test double can make it */
    static abstract class NoDestinationPropertyCompile extends GroovyCompile {

        @Override
        DirectoryProperty getDestinationDirectory() {
            null
        }

    }

    private void prune() {
        Action<Task> action = new PruneGeneratedFactories(PruneGeneratedFactories.GRAILS_FACTORIES_LOCATION,
                [new File(projectDir, HAND_AUTHORED)])
        action.execute(compileGroovy)
    }

    private void compiled(String... classNames) {
        classNames.each { String className ->
            write(new File(classesDirectory, "${className.replace('.', '/')}.class"), '')
        }
    }

    private static void write(File file, String text) {
        file.parentFile.mkdirs()
        file.text = text
    }

    private static Map<String, String> load(File file) {
        Properties properties = new Properties()
        file.withInputStream { properties.load(it) }
        properties as Map<String, String>
    }

}
