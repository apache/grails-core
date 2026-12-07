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
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.QueryException
import spock.lang.Unroll

/**
 * Every spelling of the path that createAlias is given, used three ways: the alias restricts, is projected and
 * orders. A path may start with {@code this}, go through an embedded component to an association inside it, go
 * through another association first, or start at an alias that an earlier createAlias declared. Each cell must give
 * the result the same query gives without any alias. A second alias for a path that already has one is refused, as
 * Hibernate 5 joins a path once.
 */
class AliasPathShapeMatrixSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    void setupSpec() {
        manager.registerDomainClasses(ShCountry, ShClub, ShOwner, ShPet)
    }

    void setup() {
        ShCountry c1 = new ShCountry(name: 'C1').save(failOnError: true)
        ShCountry c2 = new ShCountry(name: 'C2').save(failOnError: true)
        ShClub k1 = new ShClub(name: 'K1').save(failOnError: true)
        ShClub k2 = new ShClub(name: 'K2').save(failOnError: true)
        ShOwner a = new ShOwner(name: 'A', club: k1).save(failOnError: true)
        ShOwner b = new ShOwner(name: 'B', club: k2).save(failOnError: true)
        new ShPet(name: 'Ann', owner: a, address: new ShAddress(street: 's1', country: c1)).save(failOnError: true)
        new ShPet(name: 'Bob', owner: b, address: new ShAddress(street: 's2', country: c2)).save(failOnError: true)
        manager.session.flush()
        manager.session.clear()
    }

    /** label, the createAlias calls in order, the alias property that identifies Ann, its value for Ann, and for Bob */
    private static final List<List> SHAPES = [
            ['plain', [['owner', 'o']], 'o.name', 'A', 'B'],
            ['this prefix', [['this.owner', 'o']], 'o.name', 'A', 'B'],
            ['nested, prefix joined for it', [['owner.club', 'c']], 'c.name', 'K1', 'K2'],
            ['this prefix and nested', [['this.owner.club', 'c']], 'c.name', 'K1', 'K2'],
            ['embedded then association', [['address.country', 'c']], 'c.name', 'C1', 'C2'],
            ['this prefix, embedded then association', [['this.address.country', 'c']], 'c.name', 'C1', 'C2'],
            ['dotted path from an earlier alias', [['owner', 'o'], ['o.club', 'c']], 'c.name', 'K1', 'K2']
    ]

    /** the createAlias calls in order: the second declares an alias for a path that the first already has one for */
    private static final List<List> TWO_ALIASES_OF_ONE_PATH = [
            ['second alias of one path', [['owner', 'o'], ['owner', 'o2']]],
            ['this prefix, then a second alias', [['this.owner', 'o'], ['owner', 'o2']]],
            ['embedded association, then a second alias', [['address.country', 'c'], ['address.country', 'c2']]]
    ]

    private static List<List> cells() {
        SHAPES.collectMany { List shape -> ['restrict', 'project', 'order'].collect { String use -> [shape, use] } }
    }

    @Unroll
    void "#label used to #use"() {
        given:
        List<List<String>> aliases = shape[1]
        String aliasProperty = shape[2]
        String ann = shape[3]

        when:
        Object result = ShPet.withCriteria {
            aliases.each { List<String> a -> createAlias(a[0], a[1]) }
            switch (use) {
                case 'restrict':
                    eq(aliasProperty, ann)
                    order('name')
                    break
                case 'project':
                    eq('name', 'Ann')
                    projections {
                        property(aliasProperty)
                    }
                    break
                default:
                    order(aliasProperty, 'desc')
            }
        }

        then:
        switch (use) {
            case 'restrict':
                assert result*.name == ['Ann']
                break
            case 'project':
                assert result == [ann]
                break
            default:
                assert result*.name == ['Bob', 'Ann']
        }

        where:
        [shape, use] << cells()
        label = shape[0]
    }

    @Unroll
    void "#label is refused, as Hibernate 5 joins a path once"() {
        when:
        ShPet.withCriteria {
            aliases.each { List<String> a -> createAlias(a[0], a[1]) }
        }

        then:
        QueryException e = thrown()
        e.message.contains('duplicate association path')

        where:
        [label, aliases] << TWO_ALIASES_OF_ONE_PATH
    }

    /** a path that starts with this is written from the root of the query, so a block has no say in it: label, the block, the alias path, the alias property, Ann's value and Bob's */
    private static final List<List> ROOT_PATHS_IN_A_BLOCK = [
            ['an embedded association of the root in a block of an association', 'one', 'this.address.country', 'c.name', 'C1', 'C2'],
            ['an association of the root in a nested block', 'nested', 'this.address.country', 'c.name', 'C1', 'C2'],
            ['an association of the root that the block entity lacks, in a block', 'one', 'this.owner', 'c.name', 'A', 'B'],
            ['the same association of the root in a nested block', 'nested', 'this.owner', 'c.name', 'A', 'B']
    ]

    @Unroll
    void "a root-qualified alias path in a block: #label, with the alias restricting #side"() {
        given:
        String aliasPath = shape[2]
        String aliasProperty = shape[3]
        String value = side == 'Ann' ? shape[4] : shape[5]

        when:
        List<ShPet> pets = ShPet.withCriteria {
            if (shape[1] == 'one') {
                owner {
                    createAlias(aliasPath, 'c')
                    eq(aliasProperty, value)
                }
            } else {
                owner {
                    club {
                        createAlias(aliasPath, 'c')
                        eq(aliasProperty, value)
                    }
                }
            }
            order('name')
        }

        then: 'the alias joins the association of the root, so the pet that has the value is the only one'
        pets*.name == [side]

        where:
        [shape, side] << [ROOT_PATHS_IN_A_BLOCK, ['Ann', 'Bob']].combinations()
        label = shape[0]
    }

    @Unroll
    void "an alias for a join that a block made, #alias, in #where, restricts the owner of K1 whatever its length"() {
        when:
        List<String> names = where == 'the root' ?
                ShOwner.withCriteria {
                    club { eq('name', 'K1') }
                    createAlias('club', alias)
                    eq(alias + '.name', 'K1')
                }*.name :
                ShPet.withCriteria {
                    owner {
                        club { eq('name', 'K1') }
                        createAlias('club', alias)
                        eq(alias + '.name', 'K1')
                    }
                }*.name

        then:
        names == [where == 'the root' ? 'A' : 'Ann']

        where:
        [where, alias] << [['the root', 'a block'], ['k', 'club', 'clubAliasAa', 'clubAliasAaa', 'aVeryLongAliasForClubOfTheOwner']].combinations()
    }
}

@Entity
class ShCountry {
    String name
}

@Entity
class ShClub {
    String name
}

@Entity
class ShOwner {
    String name
    ShClub club
}

class ShAddress {
    String street
    ShCountry country
}

@Entity
class ShPet {
    String name
    ShOwner owner
    ShAddress address
    static embedded = ['address']
}
