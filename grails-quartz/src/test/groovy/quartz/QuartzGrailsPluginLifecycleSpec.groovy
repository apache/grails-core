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
package quartz

import grails.boot.config.GrailsAutoConfiguration
import grails.boot.config.GrailsEarlyPluginRegistrationPostProcessor
import grails.boot.config.GrailsPluginLifecycleInitializer
import grails.plugins.Plugin
import grails.plugins.quartz.GrailsJobFactory
import grails.plugins.quartz.QuartzJob
import grails.plugins.quartz.listeners.ExceptionPrinterJobListener
import grails.util.Environment
import grails.util.Holders
import org.apache.grails.core.plugins.DefaultPluginDiscovery
import org.apache.grails.core.plugins.PluginDiscovery
import org.grails.spring.RuntimeSpringConfigUtilities
import org.quartz.Scheduler
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.core.env.MapPropertySource
import org.springframework.core.io.DefaultResourceLoader
import org.springframework.core.io.FileSystemResource
import org.springframework.core.io.Resource
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * Starts the Quartz plugin the way an application starts it - plugin discovery, the early registration
 * phase, then the configuration classes - and covers how its beans meet the beans of other plugins and
 * of the application.
 */
class QuartzGrailsPluginLifecycleSpec extends Specification {

    @TempDir
    Path temporaryDirectory

    AnnotationConfigApplicationContext context

    void cleanup() {
        context?.close()
        Holders.clear()
        Environment.setInitializing(false)
        RuntimeSpringConfigUtilities.reset()
    }

    void 'the Quartz beans are registered once, so an application that allows no bean to be redefined starts'() {
        given:
            context = grailsContext(false)

        when:
            context.refresh()

        then:
            context.getBean('quartzScheduler') instanceof Scheduler
            context.getBean('quartzJobFactory').getClass() == GrailsJobFactory
            context.getBean(ExceptionPrinterJobListener.NAME).getClass() == ExceptionPrinterJobListener

        and: 'the beans of a job are there as well'
            context.containsBeanDefinition(LifecycleSpecJob.name + 'Class')
            context.getBean(LifecycleSpecJob.name) instanceof LifecycleSpecJob
    }

    void 'a plugin overriding Quartz beans from doWithSpring keeps them, declaring #loadOrder'() {
        given:
            context = grailsContext(allowOverriding, overridingPlugin(loadOrder))

        when:
            context.refresh()

        then:
            context.getBean('quartzJobFactory') instanceof OverridingJobFactory
            context.getBean(ExceptionPrinterJobListener.NAME) instanceof OverridingExceptionPrinterJobListener

        and: 'the beans it did not override are those of the Quartz plugin'
            context.getBean('quartzScheduler') instanceof Scheduler

        where:
            loadOrder    | allowOverriding
            'loadAfter'  | true
            'loadAfter'  | false
            'loadBefore' | true
            'loadBefore' | false
    }

    void 'an application overriding a Quartz bean in resources.groovy replaces it'() {
        given: 'a resources.groovy declaring a bean under a name the Quartz plugin uses'
            Path resources = temporaryDirectory.resolve('resources.groovy')
            Files.writeString(resources, """
beans = {
    quartzJobFactory(${OverridingJobFactory.name})
}
""")
            context = grailsContext(true)
            context.resourceLoader = new ResourcesGroovyLoader(resources)
            context.register(QuartzLifecycleApplication)

        when:
            context.refresh()

        then:
            context.getBean('quartzJobFactory') instanceof OverridingJobFactory
    }

    /**
     * A plugin overriding two of the Quartz beans from {@code doWithSpring}, loaded after or before the
     * Quartz plugin. It is compiled here rather than with the specification, which would make a plugin
     * descriptor of it.
     */
    private static Class<?> overridingPlugin(String loadOrder) {
        new GroovyClassLoader(QuartzGrailsPluginLifecycleSpec.classLoader).parseClass("""
class QuartzOverriding${loadOrder.capitalize()}GrailsPlugin extends ${Plugin.name} {

    def version = '1.0'
    def ${loadOrder} = ['quartz']

    Closure doWithSpring() {
        { ->
            quartzJobFactory(${OverridingJobFactory.name})
            ${ExceptionPrinterJobListener.NAME}(${OverridingExceptionPrinterJobListener.name})
        }
    }
}
""")
    }

    /**
     * A context set up as a Grails application is before it starts: the plugins discovered, the
     * application class recorded and the early registration phase installed. The scheduler is left
     * for the specification to start, which none of them does.
     */
    private static AnnotationConfigApplicationContext grailsContext(boolean allowOverriding, Class<?>... otherPlugins) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()
        context.allowBeanDefinitionOverriding = allowOverriding
        context.environment.propertySources.addFirst(new MapPropertySource('quartz', ['quartz.autoStartup': false]))

        List<Class<?>> pluginClasses = [QuartzGrailsPlugin]
        pluginClasses.addAll(otherPlugins)
        DefaultPluginDiscovery discovery = new DefaultPluginDiscovery(pluginClasses as Class<?>[])
        discovery.loadPluginsFromClasspath = false
        discovery.init(context.environment)
        context.beanFactory.registerSingleton(PluginDiscovery.BEAN_NAME, discovery)
        context.beanFactory.registerSingleton(GrailsEarlyPluginRegistrationPostProcessor.APPLICATION_SOURCE_CLASSES_BEAN_NAME,
                [QuartzLifecycleApplication] as Class<?>[])
        new GrailsPluginLifecycleInitializer().initialize(context)
        context
    }

    /** Hands out a resources.groovy of the specification's own, where an application keeps its own on the class path. */
    static class ResourcesGroovyLoader extends DefaultResourceLoader {

        private final Path resources

        ResourcesGroovyLoader(Path resources) {
            this.resources = resources
        }

        @Override
        Resource getResource(String location) {
            location == RuntimeSpringConfigUtilities.SPRING_RESOURCES_GROOVY ? new FileSystemResource(resources) : super.getResource(location)
        }
    }
}

/** The application class of the specification, whose one artefact is a job. */
class QuartzLifecycleApplication extends GrailsAutoConfiguration {

    @Override
    Collection<Class> classes() {
        [LifecycleSpecJob]
    }
}

class LifecycleSpecJob implements QuartzJob {

    void execute() {
    }
}

class OverridingJobFactory extends GrailsJobFactory {
}

class OverridingExceptionPrinterJobListener extends ExceptionPrinterJobListener {
}
