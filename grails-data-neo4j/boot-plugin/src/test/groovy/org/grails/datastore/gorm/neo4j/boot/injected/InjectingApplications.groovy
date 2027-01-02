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
package org.grails.datastore.gorm.neo4j.boot.injected

import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.DependsOn
import org.springframework.context.annotation.Import

import grails.gorm.annotation.Entity
import grails.gorm.services.Service
import org.grails.datastore.gorm.neo4j.boot.autoconfigure.Neo4jAutoConfiguration

/**
 * Mapped by each application of this package. An application that scans for components scans a subpackage that holds
 * the one component it is about, so that no application finds another.
 */
@Entity
class InjectedNeo4jThing {
    String name
}

@Service(InjectedNeo4jThing)
interface InjectedNeo4jThingDataService {

    Number count()
}

/**
 * A bean that takes a GORM data service.
 */
class InjectedNeo4jThingUser {

    final InjectedNeo4jThingDataService dataService

    InjectedNeo4jThingUser(InjectedNeo4jThingDataService dataService) {
        this.dataService = dataService
    }

    Number count() {
        dataService.count()
    }
}

@SpringBootApplication(scanBasePackages = 'org.grails.datastore.gorm.neo4j.boot.injected.scanned')
class ScanningApplication {
}

@SpringBootApplication(scanBasePackages = 'org.grails.datastore.gorm.neo4j.boot.injected.scanned')
@Import(Neo4jAutoConfiguration)
class ScanningImportingApplication {
}

@SpringBootApplication(scanBasePackages = 'org.grails.datastore.gorm.neo4j.boot.injected.dependson')
class ScanningDependsOnApplication {
}

@SpringBootConfiguration
@EnableAutoConfiguration
class BeanMethodApplication {

    @Bean
    InjectedNeo4jThingUser injectedNeo4jThingUser(InjectedNeo4jThingDataService dataService) {
        new InjectedNeo4jThingUser(dataService)
    }
}

@SpringBootConfiguration
@EnableAutoConfiguration
@Import(Neo4jAutoConfiguration)
class BeanMethodImportingApplication {

    @Bean
    InjectedNeo4jThingUser injectedNeo4jThingUser(InjectedNeo4jThingDataService dataService) {
        new InjectedNeo4jThingUser(dataService)
    }
}

@SpringBootConfiguration
@EnableAutoConfiguration
class BeanMethodDependsOnApplication {

    @Bean
    @DependsOn('neo4jDatastore')
    InjectedNeo4jThingUser injectedNeo4jThingUser(InjectedNeo4jThingDataService dataService) {
        new InjectedNeo4jThingUser(dataService)
    }
}
