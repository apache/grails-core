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

package grails.gorm.tests

import grails.gorm.annotation.Entity
import org.grails.orm.hibernate.HibernateDatastore
import org.grails.orm.hibernate.cfg.Settings
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

/**
 * Hierarchies that worked before the {@code grails.gorm.joinedHierarchyBelowAbstractRoot} setting existed keep working,
 * with the setting omitted, off and on.
 */
@Issue('https://github.com/apache/grails-core/issues/14423')
class JoinedRootRegressionSpec extends Specification {

    @AutoCleanup
    HibernateDatastore datastore

    private HibernateDatastore datastoreWith(Object setting, Class... classes) {
        Map<String, Object> config = [(Settings.SETTING_DB_CREATE): 'create-drop']
        if (setting != null) {
            config['grails.gorm.joinedHierarchyBelowAbstractRoot'] = setting
        }
        new HibernateDatastore(config, classes)
    }

    @Unroll
    void 'with the setting #setting, a collection of a subclass with a typed string discriminator below a plain class is read'() {
        given:
        datastore = datastoreWith(setting, JrrRoot, JrrChild, JrrTeam)

        when:
        List<String> names = JrrTeam.withTransaction {
            def team = new JrrTeam()
            team.addToChildren(new JrrChild(name: 'c'))
            team.save(failOnError: true, flush: true)
            datastore.sessionFactory.currentSession.clear()
            JrrTeam.get(team.id).children*.name
        }

        then:
        names == ['c']

        where:
        setting << [null, false, true]
    }

    @Unroll
    void 'with the setting #setting, a composite id hierarchy that declares no strategy on its base class saves and reloads'() {
        given:
        datastore = datastoreWith(setting, JrrKeyedRoot, JrrKeyedChild)

        when:
        String label = JrrKeyedRoot.withTransaction {
            new JrrKeyedChild(codeA: 'a', codeB: 'b', label: 'v').save(failOnError: true, flush: true)
            datastore.sessionFactory.currentSession.clear()
            JrrKeyedChild.list().first().label
        }

        then:
        label == 'v'

        where:
        setting << [null, false, true]
    }

    void 'with the setting on, a composite id hierarchy keeps its single table'() {
        given:
        datastore = datastoreWith(true, JrrKeyedRoot, JrrKeyedChild)

        expect:
        !datastore.sessionFactory.metamodel.entityPersister(JrrKeyedChild.name).tableName.equalsIgnoreCase('jrr_keyed_child')
    }

    void 'with the setting on, a base class with an assigned id of another name is joined and reloads'() {
        given:
        datastore = datastoreWith(true, JrrNamedRoot, JrrNamedChild)

        when:
        String label = JrrNamedRoot.withTransaction {
            def child = new JrrNamedChild(label: 'n')
            child.code = 'k'
            child.save(failOnError: true, flush: true)
            datastore.sessionFactory.currentSession.clear()
            JrrNamedChild.get('k').label
        }

        then:
        label == 'n'
        datastore.sessionFactory.metamodel.entityPersister(JrrNamedChild.name).tableName.equalsIgnoreCase('jrr_named_child')
    }
}

class JrrPlainBase {
}

@Entity
abstract class JrrRoot extends JrrPlainBase {
    Long id

    static mapping = {
        discriminator value: 'R', type: String
    }
}

@Entity
class JrrChild extends JrrRoot {
    String name

    static belongsTo = [team: JrrTeam]

    static mapping = {
        discriminator value: 'C'
    }
}

@Entity
class JrrTeam {
    Long id

    static hasMany = [children: JrrChild]
}

@Entity
abstract class JrrKeyedRoot implements Serializable {
    String codeA
    String codeB

    static mapping = {
        id composite: ['codeA', 'codeB']
    }
}

@Entity
class JrrKeyedChild extends JrrKeyedRoot {
    String label

    static mapping = {
        tablePerHierarchy false
    }
}

@Entity
abstract class JrrNamedRoot {
    String code

    static mapping = {
        id name: 'code', generator: 'assigned'
    }
}

@Entity
class JrrNamedChild extends JrrNamedRoot {
    String label

    static mapping = {
        tablePerHierarchy false
    }
}
