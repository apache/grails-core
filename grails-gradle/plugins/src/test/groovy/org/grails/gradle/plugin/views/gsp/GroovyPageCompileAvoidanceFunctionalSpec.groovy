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
package org.grails.gradle.plugin.views.gsp

import java.nio.charset.Charset
import java.nio.file.Files

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome
import spock.lang.Requires

import org.grails.gradle.plugin.core.GradleSpecification

/**
 * Covers which changes to the project's classes have its pages compiled, and its scaffolded pages
 * expanded, again.
 *
 * <p>Both read the project's classes for what a class compiled against them sees: the classes, their
 * members and signatures, and the annotations on them. A change to a method body or a private member
 * leaves them as they were. The project's AST transformations run while the pages are compiled, so a
 * change to what one does, or to a resource of theirs that registers one, compiles the pages again.</p>
 *
 * <p>The libraries other projects of the build supply are read the same way, as long as none of their
 * code can run while the pages are compiled.</p>
 *
 * @since 9.0
 */
class GroovyPageCompileAvoidanceFunctionalSpec extends GradleSpecification {

    private File projectDir

    def "a change to the project's classes that a page cannot see leaves the pages as they were"() {
        given:
        project()
        compile('compileGroovyPages')

        when: 'a method body changes, and a private method is added'
        write('src/main/groovy/Shelf.groovy', '''
            class Shelf {
                String label() { 'shelf ' + size() }
                private int size() { 3 }
            }
        ''')
        BuildResult result = compile('compileGroovyPages')

        then: 'the class is compiled again, and the pages are not'
        result.task(':compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.UP_TO_DATE

        and: 'the classpath, read for the inputs of the pages, is read when they are fingerprinted, not as the build is configured'
        result.output.contains('Configuration cache entry reused')
    }

    def "changing an application helper body with #pageKind gives #expectedOutcome for webapp pages"() {
        given: 'an application with no project dependencies or Groovy configuration'
        project()
        String helper = 'package demo; public class Labels { public static String value() { return "blue"; } }'
        write('src/main/java/demo/Labels.java', helper)
        write('src/main/webapp/index.gsp', page)
        compile('compileWebappGroovyPages')

        when:
        write('src/main/java/demo/Labels.java', helper.replace('blue', 'gold'))
        BuildResult result = compile('compileWebappGroovyPages')

        then:
        result.task(':compileJava').outcome == TaskOutcome.SUCCESS
        result.task(':compileWebappGroovyPages').outcome == expectedOutcome
        result.output.contains('Configuration cache entry reused')

        where:
        pageKind                    | expectedOutcome        | page
        'an AST test'               | TaskOutcome.SUCCESS    | '<% @groovy.transform.ASTTest(phase=org.codehaus.groovy.control.CompilePhase.SEMANTIC_ANALYSIS, value={ node.rightExpression = new org.codehaus.groovy.ast.expr.ConstantExpression(demo.Labels.value()) }) def label = "" %>${label}'
        'a type-checking extension' | TaskOutcome.SUCCESS    | '<%! @groovy.transform.TypeChecked(extensions="checks/rules.txt") def check() {} %>'
        'a runtime helper call'     | TaskOutcome.UP_TO_DATE | '${demo.Labels.value()}'
        'plain HTML markers'        | TaskOutcome.UP_TO_DATE | '<p>Allowed file extensions</p>${demo.Labels.value()}'
        'runtime marker names'      | TaskOutcome.UP_TO_DATE | '${params.extensions} ${params.ASTTest}'
    }

    def "a change to the project's classes that a page can see compiles the pages again"() {
        given:
        project()
        compile('compileGroovyPages')

        when: 'a public method is added'
        write('src/main/groovy/Shelf.groovy', '''
            class Shelf {
                String label() { 'shelf' }
                int capacity() { 3 }
            }
        ''')
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "a change to what an AST transformation of the project does compiles the pages again"() {
        given: 'a transformation in an ast source set, copied into the main classes directory as a plugin build does'
        project()
        astSourceSet()
        write('src/ast/groovy/Stamp.groovy', '''
            class Stamp {
                String stamp() { 'one' }
            }
        ''')
        compile('compileGroovyPages')

        when: 'a method body of the transformation changes'
        write('src/ast/groovy/Stamp.groovy', '''
            class Stamp {
                String stamp() { 'two' }
            }
        ''')
        BuildResult result = compile('compileGroovyPages')

        then: 'its ABI is the same, and the pages are compiled again all the same'
        result.task(':compileAstGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "a change to a resource of the ast source set compiles the pages again"() {
        given: 'transformations registered by a resource of the ast source set, copied into the main classes directory as a plugin build does'
        project()
        astSourceSet()
        write('src/ast/groovy/Stamp.groovy', "class Stamp { String stamp() { 'one' } }")
        write('src/ast/groovy/OtherStamp.groovy', "class OtherStamp { String stamp() { 'two' } }")
        write("src/ast/resources/${resource}", 'Stamp')
        write('src/main/webapp/index.gsp', 'a webapp page')
        BuildResult first = compile('compileGroovyPages')
        assert first.task(':compileWebappGroovyPages').outcome == TaskOutcome.SUCCESS

        when: 'only the resource changes, to name a class already compiled'
        write("src/ast/resources/${resource}", 'Stamp\nOtherStamp')
        BuildResult result = compile('compileGroovyPages')

        then: 'what the page compiler loads from the classpath has changed, so both page compilations run again'
        result.task(':processAstResources').outcome == TaskOutcome.SUCCESS
        result.task(':compileAstGroovy').outcome == TaskOutcome.UP_TO_DATE
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
        result.task(':compileWebappGroovyPages').outcome == TaskOutcome.SUCCESS

        where:
        resource << ['META-INF/services/org.codehaus.groovy.transform.ASTTransformation',
                     'META-INF/groovy/org.codehaus.groovy.runtime.ExtensionModule']
    }

    def "a change to a file other than a class in the project's classes directory compiles the pages again"() {
        given: 'a transformation registration a task of the build copies into the main classes directory'
        project()
        new File(projectDir, 'build.gradle').append('''
            def copyRegistrations = tasks.register('copyRegistrations', Copy) {
                from('registrations')
                into(layout.buildDirectory.dir('classes/groovy/main'))
            }
            sourceSets.main.output.classesDirs.builtBy(copyRegistrations)
            tasks.named('classes') { dependsOn(copyRegistrations) }
        ''')
        write('registrations/META-INF/services/org.codehaus.groovy.transform.ASTTransformation', 'Shelf')
        write('src/main/webapp/index.gsp', 'a webapp page')
        BuildResult first = compile('compileGroovyPages')
        assert first.task(':compileWebappGroovyPages').outcome == TaskOutcome.SUCCESS

        when: 'only the registration changes'
        write('registrations/META-INF/services/org.codehaus.groovy.transform.ASTTransformation', 'Shelf\nBookController')
        BuildResult result = compile('compileGroovyPages')

        then: 'no class changed, and what the page compiler loads from the classpath did, so both page compilations run again'
        result.task(':copyRegistrations').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovy').outcome == TaskOutcome.UP_TO_DATE
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
        result.task(':compileWebappGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "moving the project's classes to another place on the classpath compiles the pages again: #order"() {
        given: 'classes in both of the class directories of the source set'
        project()
        write('src/main/java/JavaShelf.java', 'public class JavaShelf { }')
        compile('compileGroovyPages')
        assert new File(projectDir, 'build/classes/java/main/JavaShelf.class').isFile()
        assert new File(projectDir, 'build/classes/groovy/main/Shelf.class').isFile()

        when: 'the classpath is put in another order, so a class two entries have is loaded from another of them'
        new File(projectDir, 'build.gradle').append("""
            tasks.named('compileGroovyPages') {
                def libraries = classpath
                classpath = ${reordered}
            }
        """)
        BuildResult result = compile('compileGroovyPages')

        then: 'no class changed, and which copy of a class a page is compiled against may have'
        result.task(':compileGroovy').outcome == TaskOutcome.UP_TO_DATE
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        when: 'the classpath stays in that order'
        BuildResult again = compile('compileGroovyPages')

        then:
        again.task(':compileGroovyPages').outcome == TaskOutcome.UP_TO_DATE

        where:
        order                                            | reordered
        'the project ahead of the libraries'             | 'files(sourceSets.main.output.classesDirs) + libraries'
        "the project's class directories swapped, in place" | '''files({
                    List<File> entries = libraries.files.toList()
                    List<File> dirs = sourceSets.main.output.classesDirs.files.toList()
                    Collections.swap(entries, entries.indexOf(dirs[0]), entries.indexOf(dirs[1]))
                    entries
                }).builtBy(libraries)'''
    }

    def "a library moved across the project's classes compiles the pages again, whatever else moves with it: #skipped"() {
        given: 'a classpath with an entry that holds nothing, after the classes of the project'
        project()
        if (skipped == 'an empty directory') {
            new File(projectDir, 'nothing').mkdirs()
        }
        new File(projectDir, 'build.gradle').append('''
            def order = providers.gradleProperty('order').getOrElse('before')
            tasks.named('compileGroovyPages') {
                def libraries = classpath
                def dirs = sourceSets.main.output.classesDirs
                def nothing = file('nothing')
                classpath = files({
                    List<File> project = dirs.files.toList()
                    List<File> entries = libraries.files.toList() - project - [nothing]
                    order == 'before' ? entries + project + [nothing] : [nothing] + entries.dropRight(1) + project + [entries.last()]
                }).builtBy(libraries)
            }
        ''')
        compile('compileGroovyPages')

        when: 'the last library moves behind the classes of the project, and the entry that holds nothing moves ahead of them'
        BuildResult result = executeTask('compileGroovyPages', ['-Porder=after'])

        then: 'which copy of a class both have the pages are compiled against may have changed'
        result.task(':compileGroovy').outcome == TaskOutcome.UP_TO_DATE
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        where:
        skipped << ['an empty directory', 'a missing path']
    }

    def "a library a build adds to the classpath of the pages is compared by content"() {
        given: 'a library added to the classpath the plugin gives the task'
        project()
        new File(projectDir, 'build.gradle').append("""
            tasks.named('compileGroovyPages') { classpath.from('extra-library') }
        """)
        write('extra-library/Extra.groovy', 'one')
        compile('compileGroovyPages')

        when: 'only the library changes'
        write('extra-library/Extra.groovy', 'two')
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "a namespace a class of the project declares in a private field for a plugin's controller expands its namespace's pages"() {
        given: 'a plugin whose scaffolded controller extends a class the project has a copy of, which is the one loaded'
        project()
        new File(projectDir, 'build.gradle').append("""
            sourceSets { plugin }
            dependencies { pluginImplementation localGroovy() }
            def pluginDir = tasks.register('pluginDir', Sync) {
                from(sourceSets.plugin.output)
                into(layout.buildDirectory.dir('plugin'))
            }
            dependencies { runtimeOnly files(pluginDir) }
        """)
        write('src/plugin/resources/META-INF/grails-plugin.xml', '<plugin/>')
        write('src/plugin/groovy/grails/plugin/scaffolding/annotation/Scaffold.groovy', '''
            package grails.plugin.scaffolding.annotation
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy
            @Retention(RetentionPolicy.RUNTIME)
            @interface Scaffold { Class value() }
        ''')
        write('src/plugin/groovy/Base.groovy', 'class Base { }')
        write('src/plugin/groovy/WidgetController.groovy', '''
            import grails.plugin.scaffolding.annotation.Scaffold
            @Scaffold(Long)
            class WidgetController extends Base { }
        ''')
        write('src/main/groovy/Base.groovy', 'class Base { }')
        compile('generateScaffoldedViews')
        assert scaffolded('java.lang.Long').listFiles().any { File copy -> new File(copy, 'show.gsp').isFile() }
        assert !scaffolded('java.lang.Long').listFiles().any { File copy -> new File(copy, 'admin/show.gsp').isFile() }

        when: 'the copy the project has gains a private field naming a namespace, which its ABI leaves out'
        write('src/main/groovy/Base.groovy', "class Base { private static String namespace = 'admin' }")
        BuildResult result = compile('generateScaffoldedViews')

        then: 'the namespace is seen, and the page is expanded for the domain class the plugin scaffolds'
        result.task(':compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':generateScaffoldedViews').outcome == TaskOutcome.SUCCESS
        scaffolded('java.lang.Long').listFiles().any { File copy -> new File(copy, 'admin/show.gsp').isFile() }
    }

    def "exchanging a file other than a class between the class directories of the project compiles the pages again"() {
        given: 'a descriptor at the same path in both class directories, naming another extension in each'
        project()
        write('src/main/java/JavaShelf.java', 'public class JavaShelf { }')
        new File(projectDir, 'build.gradle').append("""
            ['java', 'groovy'].each { String language ->
                def copy = tasks.register("copy\${language.capitalize()}Descriptor", Copy) {
                    from("descriptors/\${language}")
                    into(layout.buildDirectory.dir("classes/\${language}/main"))
                    // after both compilations, as a plugin's build copies its ast output in
                    mustRunAfter('compileJava', 'compileGroovy')
                }
                sourceSets.main.output.classesDirs.builtBy(copy)
                tasks.named('classes') { dependsOn(copy) }
            }
        """)
        String descriptor = 'META-INF/groovy/org.codehaus.groovy.runtime.ExtensionModule'
        write("descriptors/java/${descriptor}", 'moduleName=shelf\nmoduleVersion=1\nextensionClasses=JavaShelf')
        write("descriptors/groovy/${descriptor}", 'moduleName=shelf\nmoduleVersion=1\nextensionClasses=Shelf')
        compile('compileGroovyPages')

        when: 'the two descriptors are exchanged, so the one the compiler finds first names the other extension'
        write("descriptors/java/${descriptor}", 'moduleName=shelf\nmoduleVersion=1\nextensionClasses=Shelf')
        write("descriptors/groovy/${descriptor}", 'moduleName=shelf\nmoduleVersion=1\nextensionClasses=JavaShelf')
        BuildResult result = compile('compileGroovyPages')

        then: 'no entry of the classpath moved and no resource changed but its place, and the pages are compiled again'
        result.task(':copyJavaDescriptor').outcome == TaskOutcome.SUCCESS
        result.task(':copyGroovyDescriptor').outcome == TaskOutcome.SUCCESS
        result.task(':compileJava').outcome == TaskOutcome.UP_TO_DATE
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
        result.output.contains('Configuration cache entry reused')
    }

    def "a change to a scaffolded controller that is not read for its pages leaves them as they were"() {
        given:
        project()
        compile('generateScaffoldedViews')

        when: 'a private method is added to the controller'
        write('grails-app/controllers/BookController.groovy', '''
            import grails.plugin.scaffolding.annotation.Scaffold
            @Scaffold(Integer)
            class BookController {
                private String title() { 'books' }
            }
        ''')
        BuildResult result = compile('generateScaffoldedViews')

        then:
        result.task(':compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':generateScaffoldedViews').outcome == TaskOutcome.UP_TO_DATE

        and: 'the classes, read for the inputs of the task, are read when it is fingerprinted, not as the build is configured'
        result.output.contains('Configuration cache entry reused')
    }

    def "a change to what is read of a scaffolded controller expands its pages again"() {
        given:
        project()
        compile('generateScaffoldedViews')

        when: 'the controller scaffolds another domain class'
        write('grails-app/controllers/BookController.groovy', '''
            import grails.plugin.scaffolding.annotation.Scaffold
            @Scaffold(Long)
            class BookController { }
        ''')
        BuildResult other = compile('generateScaffoldedViews')

        then: 'the pages are expanded for it'
        other.task(':generateScaffoldedViews').outcome == TaskOutcome.SUCCESS
        scaffolded('java.lang.Long').isDirectory()
        !scaffolded('java.lang.Integer').exists()

        when: 'it declares a namespace'
        write('grails-app/controllers/BookController.groovy', '''
            import grails.plugin.scaffolding.annotation.Scaffold
            @Scaffold(Long)
            class BookController { static namespace = 'admin' }
        ''')
        BuildResult namespaced = compile('generateScaffoldedViews')

        then: 'the namespace-specific template is expanded for its domain class'
        namespaced.task(':generateScaffoldedViews').outcome == TaskOutcome.SUCCESS
        // under the copy of the templates it was expanded from, as the stand-in writes it
        scaffolded('java.lang.Long').listFiles().any { File copy -> new File(copy, 'admin/show.gsp').isFile() }
    }

    def "a namespace a controller declares only in a private field expands its namespace's pages"() {
        given: 'a page for the admin namespace is already expanded, for another controller'
        project()
        write('grails-app/controllers/admin/EventController.groovy', '''
            package admin
            import grails.plugin.scaffolding.annotation.Scaffold
            @Scaffold(String)
            class EventController { static namespace = 'admin' }
        ''')
        compile('generateScaffoldedViews')
        assert !scaffolded('java.lang.Integer').listFiles().any { File copy -> new File(copy, 'admin/show.gsp').isFile() }

        when: 'a controller gains a private field naming that namespace, with no accessor, which its ABI leaves out'
        write('grails-app/controllers/BookController.groovy', '''
            import grails.plugin.scaffolding.annotation.Scaffold
            @Scaffold(Integer)
            class BookController { private static String namespace = 'admin' }
        ''')
        BuildResult result = compile('generateScaffoldedViews')

        then: 'the namespace is seen, and the page is expanded for the domain class it scaffolds'
        result.task(':generateScaffoldedViews').outcome == TaskOutcome.SUCCESS
        scaffolded('java.lang.Integer').listFiles().any { File copy -> new File(copy, 'admin/show.gsp').isFile() }
    }

    def "a controller in two class directories that declares a namespace in only one expands its namespace's pages"() {
        given: 'the main classes declare the namespace in a private field, and another directory has the controller without it'
        project()
        new File(projectDir, 'build.gradle').append('''
            sourceSets { extra }
            dependencies { extraImplementation localGroovy(); extraImplementation sourceSets.main.output }
            tasks.named('generateScaffoldedViews') { classesDirs.from(sourceSets.extra.output.classesDirs) }
        ''')
        write('grails-app/controllers/BookController.groovy', '''
            import grails.plugin.scaffolding.annotation.Scaffold
            @Scaffold(Integer)
            class BookController { private static String namespace = 'admin' }
        ''')
        write('src/extra/groovy/BookController.groovy', '''
            import grails.plugin.scaffolding.annotation.Scaffold
            @Scaffold(Integer)
            class BookController { }
        ''')

        when:
        BuildResult result = compile('generateScaffoldedViews')

        then: 'the namespace is seen, as it was before the controllers were an input'
        result.task(':generateScaffoldedViews').outcome == TaskOutcome.SUCCESS
        scaffolded('java.lang.Integer').listFiles().any { File copy -> new File(copy, 'admin/show.gsp').isFile() }
    }

    def "adding an application.groovy compiles the pages again, and keeps the configuration cache"() {
        given:
        project()
        compile('compileGroovyPages')

        when: 'the configuration that can compute settings of the pages with the classes of the project is added'
        write('grails-app/conf/application.groovy', "grails.views.gsp.codecs.expression = 'html'")
        BuildResult result = compile('compileGroovyPages')

        then: 'whether there is one is looked for when the pages are compiled, not when the task graph is'
        result.output.contains('Configuration cache entry reused')
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "with an application.groovy a change to a method body of the project's classes compiles the pages again"() {
        given: 'a configuration that can compute its settings with the classes of the project'
        project()
        write('grails-app/conf/application.groovy', "grails.views.gsp.codecs.expression = 'html'")
        compile('compileGroovyPages')

        when: 'a method body changes, which leaves the ABI as it was'
        write('src/main/groovy/Shelf.groovy', '''
            class Shelf {
                String label() { 'another shelf' }
            }
        ''')
        BuildResult result = compile('compileGroovyPages')

        then: 'what the configuration computes may have changed, so the pages are compiled again'
        result.task(':compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "a change to a library of the build that a page cannot see leaves the pages as they were"() {
        given:
        projectWithLibraries()
        compile('compileGroovyPages')

        when: 'a method body changes, and a private method is added'
        write('shelves/src/main/groovy/Rack.groovy', '''
            class Rack {
                String label() { 'rack ' + size() }
                private int size() { 3 }
            }
        ''')
        BuildResult result = compile('compileGroovyPages')

        then: 'the library is built again, and the pages are not'
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.UP_TO_DATE

        and: 'the libraries are read when the pages are fingerprinted, not as the build is configured'
        result.output.contains('Configuration cache entry reused')
    }

    def "a change to a library of the build that a page can see compiles the pages again"() {
        given:
        projectWithLibraries()
        compile('compileGroovyPages')

        when: 'a public method is added'
        write('shelves/src/main/groovy/Rack.groovy', '''
            class Rack {
                String label() { 'rack' }
                int capacity() { 3 }
            }
        ''')
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "a library of the build is compared the same way as an archive and as a directory: #packaging"() {
        given: 'a classpath with the library in the form the build gives it'
        projectWithLibraries()
        new File(projectDir, 'build.gradle').append("""
            configurations.compileClasspath.attributes {
                attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements, '${elements}'))
            }
            tasks.named('compileGroovyPages') {
                def libraries = projectLibraries
                doLast { println "SHELVES=\${libraries.files.find { it.path.contains('shelves') }.name.endsWith('.jar') ? 'archive' : 'directory'}" }
            }
        """)
        BuildResult first = compile('compileGroovyPages')
        assert first.output.contains("SHELVES=${packaging}")

        when:
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult body = compile('compileGroovyPages')

        then:
        body.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        body.task(':compileGroovyPages').outcome == TaskOutcome.UP_TO_DATE

        when:
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' }; int capacity() { 3 } }")
        BuildResult signature = compile('compileGroovyPages')

        then:
        signature.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        where:
        packaging   | elements
        'archive'   | 'jar'
        'directory' | 'classes'
    }

    def "a file of a library of the build has the pages compiled again where a compilation reads it: #path"() {
        given:
        projectWithLibraries()
        // in a form each can be loaded in, an extension module's descriptor being properties
        write("shelves/src/main/resources/${path}", 'moduleName=shelves\nmoduleVersion=1')
        compile('compileGroovyPages')

        when:
        write("shelves/src/main/resources/${path}", 'moduleName=shelves\nmoduleVersion=2')
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':shelves:jar').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == outcome

        where:
        path                                                        | outcome
        'META-INF/groovy/org.codehaus.groovy.runtime.ExtensionModule' | TaskOutcome.SUCCESS
        'META-INF/grails-plugin.xml'                                | TaskOutcome.SUCCESS
        'checks/Extension.groovy'                                   | TaskOutcome.SUCCESS
        'META-INF/assets/shelf.js'                                  | TaskOutcome.UP_TO_DATE
        'META-INF/static/shelf.css'                                 | TaskOutcome.UP_TO_DATE
        'gsp_shelves_rack_html.data'                                | TaskOutcome.UP_TO_DATE
        'gsp_shelves_rack_linenumbers.data'                         | TaskOutcome.UP_TO_DATE
        'gsp/views.properties'                                      | TaskOutcome.UP_TO_DATE
    }

    def "a library of the build with an AST transformation has them all compared by content"() {
        given: 'a transformation in one library, which can call what another has'
        projectWithLibraries()
        write('stamps/src/main/groovy/StampTransformation.groovy', transformation('one'))
        compile('compileGroovyPages')

        when: 'a method body of the transformation changes'
        write('stamps/src/main/groovy/StampTransformation.groovy', transformation('two'))
        BuildResult own = compile('compileGroovyPages')

        then: 'its ABI is the same, and the pages are compiled again all the same'
        own.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        when: 'a method body of the other library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult other = compile('compileGroovyPages')

        then:
        other.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        other.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "code of the project that runs while the pages are compiled has the libraries of the build compared by content: #code"() {
        given:
        projectWithLibraries()
        if (code == 'an AST transformation') {
            astSourceSet()
            write('src/ast/groovy/Stamp.groovy', "class Stamp { String stamp() { 'one' } }")
        }
        else {
            write('grails-app/conf/application.groovy', "grails.views.gsp.codecs.expression = 'html'")
        }
        compile('compileGroovyPages')

        when: 'a method body it can call changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        where:
        code << ['an AST transformation', 'an application.groovy']
    }

    def "libraries of the build that change places on the classpath have the pages compiled again"() {
        given:
        projectWithLibraries()
        compile('compileGroovyPages')

        when: 'the one a class both have is loaded from is another'
        new File(projectDir, 'build.gradle').append('''
            tasks.named('compileGroovyPages') {
                def libraries = classpath
                def stamps = project(':stamps').layout.buildDirectory.dir('libs').get().asFile.path
                classpath = files({ libraries.files.sort(false) { it.path.startsWith(stamps) ? 0 : 1 } }).builtBy(libraries)
            }
        ''')
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':compileGroovy').outcome == TaskOutcome.UP_TO_DATE
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "an AST transformation registered in the main classes directory has the libraries of the build compared by content"() {
        given: 'a transformation registration copied into the main classes directory, without an ast source set or application.groovy'
        projectWithLibraries()
        new File(projectDir, 'build.gradle').append('''
            def copyRegistrations = tasks.register('copyRegistrations', Copy) {
                from('registrations')
                into(layout.buildDirectory.dir('classes/groovy/main'))
            }
            sourceSets.main.output.classesDirs.builtBy(copyRegistrations)
            tasks.named('classes') { dependsOn(copyRegistrations) }
        ''')
        write('registrations/META-INF/services/org.codehaus.groovy.transform.ASTTransformation', 'Shelf')
        compile('compileGroovyPages')

        when: 'a method body in a sibling project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult result = compile('compileGroovyPages')

        then: 'the pages are compiled again, and the configuration cache entry is reused'
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
        result.output.contains('Configuration cache entry reused')
    }

    def "a project-supplied forked page compiler has itself and sibling libraries compared by content"() {
        given: 'a project dependency supplying the forked page compiler, with no AST transformation markers'
        projectWithLibraries()
        new File(projectDir, 'settings.gradle').append("include 'pageCompiler'\n")
        new File(projectDir, 'build.gradle').text = new File(projectDir, 'build.gradle').text
                .replace("implementation files('compiler')", "implementation project(':pageCompiler')")
        write('pageCompiler/build.gradle', "plugins { id 'java-library' }")
        write('pageCompiler/src/main/java/org/grails/web/pages/GroovyPageForkedCompiler.java', '''
            package org.grails.web.pages;
            import java.io.IOException;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.Paths;
            public class GroovyPageForkedCompiler {
                public static void main(String[] args) throws IOException {
                    Path views = Paths.get(args[1], "gsp", "views.properties");
                    Files.createDirectories(views.getParent());
                    Files.writeString(views, viewPrefix() + "\\n", StandardCharsets.UTF_8);
                }
                private static String viewPrefix() {
                    return "one";
                }
            }
        ''')
        compile('compileGroovyPages')
        assert new File(projectDir, 'build/gsp-classes/main/gsp/views.properties').text.trim() == 'one'

        when: 'a private method body in the forked compiler changes'
        write('pageCompiler/src/main/java/org/grails/web/pages/GroovyPageForkedCompiler.java', '''
            package org.grails.web.pages;
            import java.io.IOException;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.Paths;
            public class GroovyPageForkedCompiler {
                public static void main(String[] args) throws IOException {
                    Path views = Paths.get(args[1], "gsp", "views.properties");
                    Files.createDirectories(views.getParent());
                    Files.writeString(views, viewPrefix() + "\\n", StandardCharsets.UTF_8);
                }
                private static String viewPrefix() {
                    return "two";
                }
            }
        ''')
        BuildResult compilerChange = compile('compileGroovyPages')

        then: 'the pages are compiled again with the updated compiler'
        compilerChange.task(':pageCompiler:compileJava').outcome == TaskOutcome.SUCCESS
        compilerChange.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
        new File(projectDir, 'build/gsp-classes/main/gsp/views.properties').text.trim() == 'two'

        when: 'a method body in a sibling project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult siblingChange = compile('compileGroovyPages')

        then: 'the sibling library is also compared by content'
        siblingChange.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        siblingChange.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "a library of the build with a Groovy type-checking extension script has sibling libraries compared by content: #scriptPath"() {
        given: 'a Groovy script resource in one library that can call a helper in another'
        projectWithLibraries()
        write("stamps/src/main/resources/${scriptPath}", 'unresolvedVariable { var -> null }')
        compile('compileGroovyPages')

        when: 'a method body in another project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        where:
        scriptPath << [
                'checks/Rules.groovy',
                'checks/Rules.gvy',
                'META-INF/static/rules.groovy',
                'META-INF/assets/rules.groovy'
        ]
    }

    def "a page declaring a type-checking extension with an arbitrary path has sibling libraries compared by content: #encoding"() {
        given: 'a page encoded with the configured charset referencing a non-standard extension script path'
        projectWithLibraries()
        new File(projectDir, 'build.gradle').append("""
            tasks.named('compileGroovyPages') {
                compileOptions.encoding.set('${encoding}')
            }
        """)
        write('stamps/src/main/resources/checks/rules.txt', 'unresolvedVariable { var -> null }')
        File page = new File(projectDir, 'grails-app/views/book/index.gsp')
        page.parentFile.mkdirs()
        Files.writeString(page.toPath(), '<%! @groovy.transform.TypeChecked(extensions = "checks/rules.txt") def check() {} %>', Charset.forName(encoding))
        compile('compileGroovyPages')

        when: 'a method body in another project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        where:
        encoding << ['UTF-8', 'UTF-16LE']
    }

    def "a page using #form with an extension path has sibling libraries compared by content"() {
        given: 'a page referencing a non-standard extension script path with valid Groovy annotation syntax'
        projectWithLibraries()
        write('stamps/src/main/resources/checks/rules.txt', 'unresolvedVariable { var -> null }')
        write('grails-app/views/book/index.gsp', pageContent)
        compile('compileGroovyPages')

        when: 'a method body in another project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        where:
        form                                       | pageContent
        'an aliased TypeChecked import'            | '<%@ page import="groovy.transform.TypeChecked as TC" %><% def bean = new Object() { @TC(extensions=\'checks/rules.txt\') String label() { \'abc\' } } %>'
        'whitespace after @'                       | '<%@ page import="groovy.transform.TypeChecked as TC" %><% def bean = new Object() { @ TC(extensions=\'checks/rules.txt\') String label() { \'abc\' } } %>'
        'a comment between key and ='              | '<%@ page import="groovy.transform.TypeChecked" %><% def bean = new Object() { @TypeChecked(extensions /* shared */ = \'checks/rules.txt\') String label() { \'abc\' } } %>'
        'a comment in a qualified annotation name'      | '<% def bean = new Object() { @groovy.transform. /* shared */ TypeChecked(extensions=\'checks/rules.txt\') String label() { \'abc\' } } %>'
        'non-ASCII whitespace before ='               | '%{ def bean = new Object() { @groovy.transform.TypeChecked(extensions\u2003=\'checks/rules.txt\') String label() { \'abc\' } } }%'
        'a line continuation before ='                | '<% def bean = new Object() { @groovy.transform.TypeChecked(extensions \\\n = \'checks/rules.txt\') String label() { \'abc\' } } %>'
        'an HTML <br> tag before = in a %{ }% block'  | '%{ def bean = new Object() { @groovy.transform.TypeChecked(extensions<br>=\'checks/rules.txt\') String label() { \'abc\' } } }%'
    }

    def "a page using #form has project libraries compared by content"() {
        given: 'a plain Java project library and a page executing a helper via @ASTTest during compilation'
        projectWithLibraries()
        write('shelves/src/main/java/demo/Labels.java', '''
            package demo;
            public class Labels {
                public static String value() { return "blue"; }
            }
        ''')
        write('grails-app/views/book/index.gsp', pageContent)
        compile('compileGroovyPages')

        when: 'only the helper method body in the project library changes'
        write('shelves/src/main/java/demo/Labels.java', '''
            package demo;
            public class Labels {
                public static String value() { return "gold"; }
            }
        ''')
        BuildResult result = compile('compileGroovyPages')

        then: 'the pages compile again'
        result.task(':shelves:compileJava').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        where:
        form                               | pageContent
        'qualified @ASTTest'               | '<% @groovy.transform.ASTTest(phase=org.codehaus.groovy.control.CompilePhase.SEMANTIC_ANALYSIS, value={ node.rightExpression = new org.codehaus.groovy.ast.expr.ConstantExpression(demo.Labels.value()) }) def label = "" %>${label}'
        'an aliased page import of ASTTest' | '<%@ page import="groovy.transform.ASTTest as Check" %><% @Check(phase=org.codehaus.groovy.control.CompilePhase.SEMANTIC_ANALYSIS, value={ node.rightExpression = new org.codehaus.groovy.ast.expr.ConstantExpression(demo.Labels.value()) }) def label = "" %>${label}'
        'an aliased scriptlet import of ASTTest' | '<% import groovy.transform.ASTTest as Check; @Check(phase=org.codehaus.groovy.control.CompilePhase.SEMANTIC_ANALYSIS, value={ node.rightExpression = new org.codehaus.groovy.ast.expr.ConstantExpression(demo.Labels.value()) }) def label = "" %>${label}'
        'a star import with @ASTTest'      | '<%@ page import="groovy.transform.*" %><% @ASTTest(phase=org.codehaus.groovy.control.CompilePhase.SEMANTIC_ANALYSIS, value={ node.rightExpression = new org.codehaus.groovy.ast.expr.ConstantExpression(demo.Labels.value()) }) def label = "" %>${label}'
    }

    def "changing collected annotations on an @AnnotationCollector in a library compiles the pages again"() {
        given: 'a project library declaring an @AnnotationCollector and a sibling library'
        projectWithLibraries()
        write('shelves/src/main/groovy/demo/Rules.groovy', '''
            package demo
            import groovy.transform.AnnotationCollector
            import groovy.transform.CompileStatic
            @AnnotationCollector
            @CompileStatic
            @interface Rules { }
        ''')
        write('shelves/src/main/groovy/demo/Helper.groovy', '''
            package demo
            class Helper {
                static String format(Object value) { 'object' }
                static String format(String value) { 'string' }
            }
        ''')
        compile('compileGroovyPages')

        when: 'only the collected annotation changes from @CompileStatic to @CompileDynamic'
        write('shelves/src/main/groovy/demo/Rules.groovy', '''
            package demo
            import groovy.transform.AnnotationCollector
            import groovy.transform.CompileDynamic
            @AnnotationCollector
            @CompileDynamic
            @interface Rules { }
        ''')
        BuildResult collectorChange = compile('compileGroovyPages')

        then: 'the pages compile again because @AnnotationCollector stores collected annotations in generated helper bytecode'
        collectorChange.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        collectorChange.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        when: 'a method body changes in a sibling project library'
        write('stamps/src/main/groovy/Ink.groovy', "class Ink { String colour() { 'red' } }")
        BuildResult siblingChange = compile('compileGroovyPages')

        then: 'sibling project libraries are also compared by content'
        siblingChange.task(':stamps:compileGroovy').outcome == TaskOutcome.SUCCESS
        siblingChange.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "changing a public method signature on a private nested superclass in a library compiles the pages again"() {
        given: 'a public nested class extending a private nested superclass in a project library'
        projectWithLibraries()
        write('shelves/src/main/groovy/demo/NestedHelper.groovy', '''
            package demo
            class NestedHelper {
                private static class Data {
                    public Integer amount() { 12 }
                }
                public static class Details extends Data { }
                public Details getData() { new Details() }
            }
        ''')
        compile('compileGroovyPages')

        when: 'only the method body on the private nested superclass changes'
        write('shelves/src/main/groovy/demo/NestedHelper.groovy', '''
            package demo
            class NestedHelper {
                private static class Data {
                    public Integer amount() { 13 }
                }
                public static class Details extends Data { }
                public Details getData() { new Details() }
            }
        ''')
        BuildResult bodyOnly = compile('compileGroovyPages')

        then: 'pages stay up to date'
        bodyOnly.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        bodyOnly.task(':compileGroovyPages').outcome == TaskOutcome.UP_TO_DATE

        when: 'the return type of the inherited public method on the private nested superclass changes'
        write('shelves/src/main/groovy/demo/NestedHelper.groovy', '''
            package demo
            class NestedHelper {
                private static class Data {
                    public String amount() { 'abc' }
                }
                public static class Details extends Data { }
                public Details getData() { new Details() }
            }
        ''')
        BuildResult signatureChange = compile('compileGroovyPages')

        then: 'the pages compile again'
        signatureChange.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        signatureChange.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "changing a parameter annotation on a private nested superclass in a library compiles the pages again"() {
        given: 'a public nested class inheriting a @ClosureParams-annotated method from a private nested superclass'
        projectWithLibraries()
        write('shelves/src/main/groovy/demo/A.groovy', "package demo\nclass A { String label() { 'a' } }")
        write('shelves/src/main/groovy/demo/B.groovy', "package demo\nclass B { String label() { 'b' } }")
        write('shelves/src/main/groovy/demo/NestedAnnotatedHelper.groovy', '''
            package demo
            import groovy.transform.stc.ClosureParams
            import groovy.transform.stc.SimpleType
            class NestedAnnotatedHelper {
                private static class Data {
                    public Object read(@ClosureParams(value = SimpleType, options = 'demo.A') Closure c) {
                        c.call(new A())
                    }
                }
                public static class Details extends Data { }
                public Details getData() { new Details() }
            }
        ''')
        compile('compileGroovyPages')

        when: 'only the method body on the private nested superclass changes'
        write('shelves/src/main/groovy/demo/NestedAnnotatedHelper.groovy', '''
            package demo
            import groovy.transform.stc.ClosureParams
            import groovy.transform.stc.SimpleType
            class NestedAnnotatedHelper {
                private static class Data {
                    public Object read(@ClosureParams(value = SimpleType, options = 'demo.A') Closure c) {
                        Object result = c.call(new A())
                        result
                    }
                }
                public static class Details extends Data { }
                public Details getData() { new Details() }
            }
        ''')
        BuildResult bodyOnly = compile('compileGroovyPages')

        then: 'pages stay up to date'
        bodyOnly.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        bodyOnly.task(':compileGroovyPages').outcome == TaskOutcome.UP_TO_DATE

        when: 'the @ClosureParams annotation option on the private nested superclass changes from demo.A to demo.B'
        write('shelves/src/main/groovy/demo/NestedAnnotatedHelper.groovy', '''
            package demo
            import groovy.transform.stc.ClosureParams
            import groovy.transform.stc.SimpleType
            class NestedAnnotatedHelper {
                private static class Data {
                    public Object read(@ClosureParams(value = SimpleType, options = 'demo.B') Closure c) {
                        c.call(new B())
                    }
                }
                public static class Details extends Data { }
                public Details getData() { new Details() }
            }
        ''')
        BuildResult annotationChange = compile('compileGroovyPages')

        then: 'the pages compile again'
        annotationChange.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        annotationChange.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "changing a private field type in a library of the build compiles the pages again"() {
        given: 'a library class with a private field and overloaded methods'
        projectWithLibraries()
        write('shelves/src/main/groovy/demo/Helper.groovy', '''
            package demo
            class Helper {
                private Integer amount = 12
                static String format(Integer value) { "int:${value}" }
                static String format(String value) { "str:${value}" }
            }
        ''')
        compile('compileGroovyPages')

        when: 'only a method body changes'
        write('shelves/src/main/groovy/demo/Helper.groovy', '''
            package demo
            class Helper {
                private Integer amount = 12
                static String format(Integer value) { "integer:${value}" }
                static String format(String value) { "str:${value}" }
            }
        ''')
        BuildResult bodyOnly = compile('compileGroovyPages')

        then: 'pages stay up to date'
        bodyOnly.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        bodyOnly.task(':compileGroovyPages').outcome == TaskOutcome.UP_TO_DATE

        when: 'the private field type changes from Integer to String'
        write('shelves/src/main/groovy/demo/Helper.groovy', '''
            package demo
            class Helper {
                private String amount = 'abc'
                static String format(Integer value) { "integer:${value}" }
                static String format(String value) { "str:${value}" }
            }
        ''')
        BuildResult fieldTypeChange = compile('compileGroovyPages')

        then: 'the pages compile again because Groovy static compilation can observe the private field type via .@'
        fieldTypeChange.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        fieldTypeChange.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "a multi-release project JAR supplying the forked compiler has itself and sibling libraries compared by content"() {
        given: 'a multi-release project JAR placing GroovyPageForkedCompiler exclusively under META-INF/versions/21'
        projectWithLibraries()
        new File(projectDir, 'settings.gradle').append("include 'pageCompiler'\n")
        new File(projectDir, 'build.gradle').text = new File(projectDir, 'build.gradle').text
                .replace("implementation files('compiler')", "implementation project(':pageCompiler')")
        write('pageCompiler/build.gradle', '''
            plugins { id 'java-library' }
            tasks.named('jar', Jar) {
                manifest { attributes('Multi-Release': 'true') }
                eachFile { details ->
                    if (details.path == 'org/grails/web/pages/GroovyPageForkedCompiler.class') {
                        details.path = 'META-INF/versions/21/' + details.path
                    }
                }
            }
        ''')
        write('pageCompiler/src/main/java/org/grails/web/pages/GroovyPageForkedCompiler.java', '''
            package org.grails.web.pages;
            import java.io.IOException;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.Paths;
            public class GroovyPageForkedCompiler {
                public static void main(String[] args) throws IOException {
                    Path views = Paths.get(args[1], "gsp", "views.properties");
                    Files.createDirectories(views.getParent());
                    Files.writeString(views, viewPrefix() + "\\n", StandardCharsets.UTF_8);
                }
                private static String viewPrefix() {
                    return "one";
                }
            }
        ''')
        compile('compileGroovyPages')
        assert new File(projectDir, 'build/gsp-classes/main/gsp/views.properties').text.trim() == 'one'

        when: 'a private method body in the versioned compiler changes'
        write('pageCompiler/src/main/java/org/grails/web/pages/GroovyPageForkedCompiler.java', '''
            package org.grails.web.pages;
            import java.io.IOException;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import java.nio.file.Paths;
            public class GroovyPageForkedCompiler {
                public static void main(String[] args) throws IOException {
                    Path views = Paths.get(args[1], "gsp", "views.properties");
                    Files.createDirectories(views.getParent());
                    Files.writeString(views, viewPrefix() + "\\n", StandardCharsets.UTF_8);
                }
                private static String viewPrefix() {
                    return "two";
                }
            }
        ''')
        BuildResult compilerChange = compile('compileGroovyPages')

        then:
        compilerChange.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
        new File(projectDir, 'build/gsp-classes/main/gsp/views.properties').text.trim() == 'two'

        when: 'a method body in a sibling project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult siblingChange = compile('compileGroovyPages')

        then:
        siblingChange.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        siblingChange.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "an ExtensionModule declaring moduleFactory has project libraries compared by content: #descriptor"() {
        given: 'a library registering an ExtensionModule with a moduleFactory'
        projectWithLibraries()
        write('stamps/src/main/java/demo/Factory.java', '''
            package demo;
            import java.util.Collections;
            import java.util.List;
            import java.util.Properties;
            import org.codehaus.groovy.runtime.m12n.ExtensionModule;
            import org.codehaus.groovy.runtime.m12n.PropertiesModuleFactory;
            import org.codehaus.groovy.runtime.m12n.SimpleExtensionModule;
            public class Factory extends PropertiesModuleFactory {
                @Override
                public ExtensionModule newModule(Properties properties, ClassLoader classLoader) {
                    return new SimpleExtensionModule(properties.getProperty("moduleName"), properties.getProperty("moduleVersion")) {
                        @Override
                        public List<Class> getInstanceMethodsExtensionClasses() {
                            return Collections.emptyList();
                        }
                        @Override
                        public List<Class> getStaticMethodsExtensionClasses() {
                            return Collections.emptyList();
                        }
                    };
                }
            }
        ''')
        write("stamps/src/main/resources/${descriptor}", 'moduleName=stamps\nmoduleVersion=1\nmoduleFactory=demo.Factory')
        compile('compileGroovyPages')

        when: 'a method body in a sibling project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS

        where:
        descriptor << [
                'META-INF/groovy/org.codehaus.groovy.runtime.ExtensionModule',
                'META-INF/services/org.codehaus.groovy.runtime.ExtensionModule'
        ]
    }

    def "a project archive with an unrecognized extension is compared by content"() {
        given: 'a project archive with a .bin extension that Gradle CompileClasspath ignores'
        projectWithLibraries()
        new File(projectDir, 'shelves/build.gradle').append('''
            tasks.named('jar', Jar) {
                archiveExtension.set('bin')
            }
        ''')
        compile('compileGroovyPages')

        when: 'a public method signature in the .bin archive changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'rack' }; int capacity() { 3 } }")
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':shelves:jar').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    @Requires({ !os.windows })
    def "an extensionless symlink targeting a Groovy configuration file has project libraries compared by content"() {
        given: 'an extensionless symlink in grailsConfigurationPaths targeting settings.groovy'
        projectWithLibraries()
        write('grails-app/conf/settings.groovy', "grails.views.gsp.codecs.expression = 'html'")
        File target = new File(projectDir, 'grails-app/conf/settings.groovy')
        File link = new File(projectDir, 'grails-app/conf/app-config')
        Files.createSymbolicLink(link.toPath(), target.toPath())
        new File(projectDir, 'build.gradle').append('''
            tasks.named('compileGroovyPages') {
                grailsConfigurationPaths.setFrom(file('grails-app/conf/app-config'))
            }
        ''')
        compile('compileGroovyPages')

        when: 'a method body in a sibling project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "a library of the build registering a CharsetProvider has project libraries compared by content"() {
        given: 'a library registering a CharsetProvider service'
        projectWithLibraries()
        write('stamps/src/main/resources/META-INF/services/java.nio.charset.spi.CharsetProvider', 'demo.CustomCharsetProvider')
        compile('compileGroovyPages')

        when: 'a method body in a sibling project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult result = compile('compileGroovyPages')

        then:
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    def "non-page files under src/main/webapp are not scanned for type-checking extensions"() {
        given: 'a webapp page alongside a static non-page file containing TypeChecked extensions text'
        projectWithLibraries()
        write('src/main/webapp/index.gsp', 'a webapp page')
        write('src/main/webapp/downloads/readme.txt', '@TypeChecked(extensions = "checks/rules.txt")')
        compile('compileWebappGroovyPages')

        when: 'a method body in a project library changes'
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'another rack' } }")
        BuildResult result = compile('compileWebappGroovyPages')

        then: 'the static file did not trigger content fallback, so webapp pages stay up to date'
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileWebappGroovyPages').outcome == TaskOutcome.UP_TO_DATE
    }

    def "moving a class between libraries of the build across an external library compiles the pages again"() {
        given: 'two project library directories separated by an external library on the classpath'
        projectWithLibraries()
        new File(projectDir, 'build.gradle').append('''
            configurations.compileClasspath.attributes {
                attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements, 'classes'))
            }
            tasks.named('compileGroovyPages') {
                def original = classpath
                def shelvesDir = project(':shelves').layout.buildDirectory.dir('classes/groovy/main').get().asFile
                def stampsDir = project(':stamps').layout.buildDirectory.dir('classes/groovy/main').get().asFile
                def external = file('external-shadow')
                classpath = files({
                    List<File> rest = original.files.toList() - [shelvesDir, stampsDir]
                    [shelvesDir, external, stampsDir] + rest
                }).builtBy(original)
            }
        ''')
        write('external-shadow/Marker.txt', 'external')
        write('shelves/src/main/groovy/example/Model.groovy', 'package example\nclass Model { String name() { "a" } }')
        compile('compileGroovyPages')

        when: 'the class moves unchanged from the library ahead of the external entry to the one behind it'
        assert new File(projectDir, 'shelves/src/main/groovy/example/Model.groovy').delete()
        write('stamps/src/main/groovy/example/Model.groovy', 'package example\nclass Model { String name() { "a" } }')
        BuildResult result = compile('compileGroovyPages')

        then: 'which copy of the class is loaded may now be shadowed by the external library, so the pages compile again'
        result.task(':shelves:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':stamps:compileGroovy').outcome == TaskOutcome.SUCCESS
        result.task(':compileGroovyPages').outcome == TaskOutcome.SUCCESS
    }

    /** The project with two others of its build it depends on, {@code shelves} ahead of {@code stamps}. */
    private void projectWithLibraries() {
        project()
        new File(projectDir, 'settings.gradle').append("\ninclude 'shelves', 'stamps'\n")
        new File(projectDir, 'build.gradle').append('''
            dependencies {
                implementation project(':shelves')
                implementation project(':stamps')
            }
        ''')
        ['shelves', 'stamps'].each { String library ->
            // java-library offers the class directories beside the archive
            write("${library}/build.gradle", "plugins { id 'groovy'; id 'java-library' }\ndependencies { implementation localGroovy() }")
        }
        write('shelves/src/main/groovy/Rack.groovy', "class Rack { String label() { 'rack' } }")
        write('stamps/src/main/groovy/Ink.groovy', "class Ink { String colour() { 'blue' } }")
    }

    private static String transformation(String stamp) {
        """
            import org.codehaus.groovy.ast.ASTNode
            import org.codehaus.groovy.control.CompilePhase
            import org.codehaus.groovy.control.SourceUnit
            import org.codehaus.groovy.transform.ASTTransformation
            import org.codehaus.groovy.transform.GroovyASTTransformation
            @GroovyASTTransformation(phase = CompilePhase.CANONICALIZATION)
            class StampTransformation implements ASTTransformation {
                void visit(ASTNode[] nodes, SourceUnit source) { println '${stamp}' }
            }
        """
    }

    private void project() {
        projectDir = setupTestResourceProject('gsp-compile-classpath').projectDir
        new File(projectDir, 'build.gradle').append('''
            dependencies {
                implementation localGroovy()
                implementation files('compiler')
                runtimeOnly files('generator')
            }
            sourceSets.main.groovy.srcDir('grails-app/controllers')
        ''')
        // the page compiler comes from grails-web-gsp and the generator from grails-scaffolding, which
        // this build cannot depend on: the tests' stand-ins record what they are handed instead
        [['generator', 'org/apache/grails/scaffolding/ScaffoldedPagesGenerator.class'],
         ['compiler', 'org/grails/web/pages/GroovyPageForkedCompiler.class'],
         ['compiler', 'org/grails/gradle/plugin/views/RecordingForkedCompiler.class']].each { String dir, String standIn ->
            File standInClass = new File(projectDir, "${dir}/${standIn}")
            standInClass.parentFile.mkdirs()
            standInClass.bytes = getClass().classLoader.getResource(standIn).bytes
        }
        write('src/main/groovy/grails/plugin/scaffolding/annotation/Scaffold.groovy', '''
            package grails.plugin.scaffolding.annotation
            import java.lang.annotation.Retention
            import java.lang.annotation.RetentionPolicy
            @Retention(RetentionPolicy.RUNTIME)
            @interface Scaffold { Class value() }
        ''')
        write('src/main/groovy/Shelf.groovy', '''
            class Shelf {
                String label() { 'shelf' }
            }
        ''')
        write('grails-app/controllers/BookController.groovy', '''
            import grails.plugin.scaffolding.annotation.Scaffold
            @Scaffold(Integer)
            class BookController { }
        ''')
        write('src/main/templates/scaffolding/show.gsp', 'show ${className}')
        write('src/main/templates/scaffolding/admin/show.gsp', 'admin show ${className}')
        write('grails-app/views/book/index.gsp', 'a page')
    }

    /** An ast source set whose output is copied into the main classes directory, as a plugin's build does. */
    private void astSourceSet() {
        new File(projectDir, 'build.gradle').append('''
            sourceSets { ast }
            dependencies { astImplementation localGroovy() }
            def copyAstClasses = tasks.register('copyAstClasses', Copy) {
                from(sourceSets.ast.output)
                into(layout.buildDirectory.dir('classes/groovy/main'))
            }
            sourceSets.main.output.classesDirs.builtBy(copyAstClasses)
            tasks.named('classes') { dependsOn(copyAstClasses) }
        ''')
    }

    private void write(String path, String content) {
        File file = new File(projectDir, path)
        file.parentFile.mkdirs()
        file.text = content.stripIndent()
    }

    private File scaffolded(String domain) {
        new File(projectDir, "build/generated/scaffolded-views/grails-scaffolded/${domain}")
    }

    private BuildResult compile(String taskName) {
        executeTask(taskName)
    }
}
