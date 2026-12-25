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

import grails.gorm.DetachedCriteria
import grails.gorm.PagedResultList
import grails.gorm.annotation.Entity
import org.apache.grails.data.hibernate5.core.GrailsDataHibernate5TckManager
import org.apache.grails.data.testing.tck.base.GrailsDataTckSpec
import org.hibernate.Hibernate

import jakarta.persistence.criteria.JoinType
import java.util.regex.Pattern

/**
 * What a finder and a list return, with what they fetched and the total of a page, when they fetch a collection and
 * sort by an association of its elements: the offset of a finder that returns one instance, a page whose
 * {@code max} is the largest integer, and a static {@code list} whose {@code sort} argument is neither a
 * {@code String} nor a {@code Map}, for which the sort of the mapping applies. The mapping sorts a team by its name in
 * descending order, and a team has its members as a bag or as a list. Each row was measured on 8.0.x as well: a
 * feature says where its rows differ there.
 * <p>
 * The Hibernate 5 port of the Hibernate 7 specification of the same name, with the same entities, data, calls,
 * features and rows. Each expected value is the value that Hibernate 5 returns on this branch, and a row or a
 * condition whose value differs on Hibernate 7 gives the Hibernate 7 value in a comment.
 * <p>
 * Adaptations to Hibernate 5:
 * <ul>
 * <li>the base class is {@code GrailsDataTckSpec} with the Hibernate 5 TCK manager, which is given the default
 *     mapping {@code id generator: 'identity'} that the Hibernate 7 TCK manager configures; the
 *     {@code ByteBuddyGroovyProxyFactory} proxy factory of the Hibernate 7 TCK manager does not exist for Hibernate 5;</li>
 * <li>an error row records the first 90 characters of the message of the root cause after the classes of the
 *     exception and of the root cause, which is all that the Hibernate 7 specification records; a row that fails
 *     with the same exceptions on Hibernate 7 says so in its comment.</li>
 * </ul>
 */
class RequestedJoinPagedFinderSpec extends GrailsDataTckSpec<GrailsDataHibernate5TckManager> {

    private static final Map<String, Object> EXPECTED = [
            '1 BagTeam findWhere offset0 sort members.contract.name fetch=[members:join]': 'A[a3]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 BagTeam findAllWhere max1 offset0 sort members.contract.name fetch=[members:join]': 'A[a3]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 BagTeam findByKind offset0 sort members.contract.name fetch=[members:join]': 'A[a1,a2,a3]',
            '1 BagTeam findAllByKind max1 offset0 sort members.contract.name fetch=[members:join]': 'A[a3]', // Hibernate 7: 'A[a1,a2,a3]'
            // A row with a pattern reads from offset 1 with a row limit: the rows of the member a3 of A and of C tie on a null contract name, and H2 sorts such a page around a random pivot, so either of them can be the first row of the page
            '1 BagTeam findWhere offset1 sort members.contract.name fetch=[members:join]': ~/A\[a3\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 BagTeam findAllWhere max1 offset1 sort members.contract.name fetch=[members:join]': ~/A\[a3\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 BagTeam findByKind offset1 sort members.contract.name fetch=[members:join]': ~/A\[a1,a2\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 BagTeam findAllByKind max1 offset1 sort members.contract.name fetch=[members:join]': ~/A\[a3\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 BagTeam findWhere offset2 sort members.contract.name fetch=[members:join]': 'A[a1]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findAllWhere max1 offset2 sort members.contract.name fetch=[members:join]': 'A[a1]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findByKind offset2 sort members.contract.name fetch=[members:join]': 'A[a1,a2]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findAllByKind max1 offset2 sort members.contract.name fetch=[members:join]': 'A[a1]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findWhere offset3 sort members.contract.name fetch=[members:join]': 'A[a2]', // Hibernate 7: 'null'
            '1 BagTeam findAllWhere max1 offset3 sort members.contract.name fetch=[members:join]': 'A[a2]', // Hibernate 7: ''
            '1 BagTeam findByKind offset3 sort members.contract.name fetch=[members:join]': 'A[a2]', // Hibernate 7: 'null'
            '1 BagTeam findAllByKind max1 offset3 sort members.contract.name fetch=[members:join]': 'A[a2]', // Hibernate 7: ''
            '1 BagTeam findAllWhere sort members.contract.name fetch=[members:join]': 'A[a1,a2,a3]+C[]+B[b1]',
            '1 BagTeam findWhere offset0 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 BagTeam findAllWhere max1 offset0 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 BagTeam findByKind offset0 sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2,a3]',
            '1 BagTeam findAllByKind max1 offset0 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 BagTeam findWhere offset1 sort members.contract.name fetch=[members:LEFT]': ~/[AC]\[lazy\]/, // Hibernate 7: 'C[]'
            '1 BagTeam findAllWhere max1 offset1 sort members.contract.name fetch=[members:LEFT]': ~/[AC]\[lazy\]/, // Hibernate 7: 'C[]'
            '1 BagTeam findByKind offset1 sort members.contract.name fetch=[members:LEFT]': ~/[AC]\[lazy\]/, // Hibernate 7: 'C[]'
            '1 BagTeam findAllByKind max1 offset1 sort members.contract.name fetch=[members:LEFT]': ~/[AC]\[lazy\]/, // Hibernate 7: 'C[]'
            '1 BagTeam findWhere offset2 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findAllWhere max1 offset2 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findByKind offset2 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findAllByKind max1 offset2 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findWhere offset3 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'null'
            '1 BagTeam findAllWhere max1 offset3 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: ''
            '1 BagTeam findByKind offset3 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'null'
            '1 BagTeam findAllByKind max1 offset3 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: ''
            '1 BagTeam findAllWhere sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2,a3]+C[]+B[b1]',
            '1 BagTeam findWhere offset0 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 BagTeam findAllWhere max1 offset0 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 BagTeam findByKind offset0 sort members.contract.name fetch=[members:INNER]': 'A[a1,a2,a3]',
            '1 BagTeam findAllByKind max1 offset0 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 BagTeam findWhere offset1 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findAllWhere max1 offset1 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findByKind offset1 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findAllByKind max1 offset1 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 BagTeam findWhere offset2 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'null'
            '1 BagTeam findAllWhere max1 offset2 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: ''
            '1 BagTeam findByKind offset2 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'null'
            '1 BagTeam findAllByKind max1 offset2 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: ''
            '1 BagTeam findWhere offset3 sort members.contract.name fetch=[members:INNER]': 'B[lazy]', // Hibernate 7: 'null'
            '1 BagTeam findAllWhere max1 offset3 sort members.contract.name fetch=[members:INNER]': 'B[lazy]', // Hibernate 7: ''
            '1 BagTeam findByKind offset3 sort members.contract.name fetch=[members:INNER]': 'B[lazy]', // Hibernate 7: 'null'
            '1 BagTeam findAllByKind max1 offset3 sort members.contract.name fetch=[members:INNER]': 'B[lazy]', // Hibernate 7: ''
            '1 BagTeam findAllWhere sort members.contract.name fetch=[members:INNER]': 'A[a1,a2,a3]+B[b1]',
            '1 BagTeam findWhere offset0 sort members.contract.name fetch=[:]': 'A[lazy]',
            '1 BagTeam findAllWhere max1 offset0 sort members.contract.name fetch=[:]': 'A[lazy]',
            '1 BagTeam findByKind offset0 sort members.contract.name fetch=[:]': 'A[lazy]',
            '1 BagTeam findAllByKind max1 offset0 sort members.contract.name fetch=[:]': 'A[lazy]',
            '1 BagTeam findWhere offset1 sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]/, // Hibernate 7: 'A[lazy]', one of the alternatives
            '1 BagTeam findAllWhere max1 offset1 sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]/, // Hibernate 7: 'A[lazy]', one of the alternatives
            '1 BagTeam findByKind offset1 sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]/, // Hibernate 7: 'A[lazy]', one of the alternatives
            '1 BagTeam findAllByKind max1 offset1 sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]/, // Hibernate 7: 'A[lazy]', one of the alternatives
            '1 BagTeam findWhere offset2 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'B[lazy]'
            '1 BagTeam findAllWhere max1 offset2 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'B[lazy]'
            '1 BagTeam findByKind offset2 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'B[lazy]'
            '1 BagTeam findAllByKind max1 offset2 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'B[lazy]'
            '1 BagTeam findWhere offset3 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'null'
            '1 BagTeam findAllWhere max1 offset3 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: ''
            '1 BagTeam findByKind offset3 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'null'
            '1 BagTeam findAllByKind max1 offset3 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: ''
            '1 BagTeam findAllWhere sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+B[lazy]', // Hibernate 7: 'A[lazy]+B[lazy]'
            '1 BagTeam criteria get offset0 {join members; order members.contract.name}': 'A[a3]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 BagTeam detached find offset0 join members sort': 'A[a3] T=5', // Hibernate 7: 'A[a1,a2,a3] T=3'
            '1 BagTeam criteria get offset1 {join members; order members.contract.name}': ~/A\[a3\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 BagTeam detached find offset1 join members sort': ~/(A\[a3\]|C\[\]) T=5/, // Hibernate 7: 'C[] T=3'
            '1 BagTeam criteria get offset2 {join members; order members.contract.name}': 'A[a1]', // Hibernate 7: 'B[b1]'
            '1 BagTeam detached find offset2 join members sort': 'A[a1] T=5', // Hibernate 7: 'B[b1] T=3'
            '1 ListTeam findWhere offset0 sort members.contract.name fetch=[members:join]': 'A[null,null,a3]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam findAllWhere max1 offset0 sort members.contract.name fetch=[members:join]': 'A[null,null,a3]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam findByKind offset0 sort members.contract.name fetch=[members:join]': 'A[a1,a2,a3]',
            '1 ListTeam findAllByKind max1 offset0 sort members.contract.name fetch=[members:join]': 'A[null,null,a3]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam findWhere offset1 sort members.contract.name fetch=[members:join]': ~/A\[null,null,a3\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 ListTeam findAllWhere max1 offset1 sort members.contract.name fetch=[members:join]': ~/A\[null,null,a3\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 ListTeam findByKind offset1 sort members.contract.name fetch=[members:join]': ~/A\[a1,a2\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 ListTeam findAllByKind max1 offset1 sort members.contract.name fetch=[members:join]': ~/A\[null,null,a3\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 ListTeam findWhere offset2 sort members.contract.name fetch=[members:join]': 'A[a1]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findAllWhere max1 offset2 sort members.contract.name fetch=[members:join]': 'A[a1]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findByKind offset2 sort members.contract.name fetch=[members:join]': 'A[a1,a2]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findAllByKind max1 offset2 sort members.contract.name fetch=[members:join]': 'A[a1]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findWhere offset3 sort members.contract.name fetch=[members:join]': 'A[null,a2]', // Hibernate 7: 'null'
            '1 ListTeam findAllWhere max1 offset3 sort members.contract.name fetch=[members:join]': 'A[null,a2]', // Hibernate 7: ''
            '1 ListTeam findByKind offset3 sort members.contract.name fetch=[members:join]': 'A[null,a2]', // Hibernate 7: 'null'
            '1 ListTeam findAllByKind max1 offset3 sort members.contract.name fetch=[members:join]': 'A[null,a2]', // Hibernate 7: ''
            '1 ListTeam findAllWhere sort members.contract.name fetch=[members:join]': 'A[a1,a2,a3]+C[]+B[b1]',
            '1 ListTeam findWhere offset0 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam findAllWhere max1 offset0 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam findByKind offset0 sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2,a3]',
            '1 ListTeam findAllByKind max1 offset0 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam findWhere offset1 sort members.contract.name fetch=[members:LEFT]': ~/[AC]\[lazy\]/, // Hibernate 7: 'C[]'
            '1 ListTeam findAllWhere max1 offset1 sort members.contract.name fetch=[members:LEFT]': ~/[AC]\[lazy\]/, // Hibernate 7: 'C[]'
            '1 ListTeam findByKind offset1 sort members.contract.name fetch=[members:LEFT]': ~/[AC]\[lazy\]/, // Hibernate 7: 'C[]'
            '1 ListTeam findAllByKind max1 offset1 sort members.contract.name fetch=[members:LEFT]': ~/[AC]\[lazy\]/, // Hibernate 7: 'C[]'
            '1 ListTeam findWhere offset2 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findAllWhere max1 offset2 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findByKind offset2 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findAllByKind max1 offset2 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findWhere offset3 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'null'
            '1 ListTeam findAllWhere max1 offset3 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: ''
            '1 ListTeam findByKind offset3 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: 'null'
            '1 ListTeam findAllByKind max1 offset3 sort members.contract.name fetch=[members:LEFT]': 'A[lazy]', // Hibernate 7: ''
            '1 ListTeam findAllWhere sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2,a3]+C[]+B[b1]',
            '1 ListTeam findWhere offset0 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam findAllWhere max1 offset0 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam findByKind offset0 sort members.contract.name fetch=[members:INNER]': 'A[a1,a2,a3]',
            '1 ListTeam findAllByKind max1 offset0 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam findWhere offset1 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findAllWhere max1 offset1 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findByKind offset1 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findAllByKind max1 offset1 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'B[b1]'
            '1 ListTeam findWhere offset2 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'null'
            '1 ListTeam findAllWhere max1 offset2 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: ''
            '1 ListTeam findByKind offset2 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: 'null'
            '1 ListTeam findAllByKind max1 offset2 sort members.contract.name fetch=[members:INNER]': 'A[lazy]', // Hibernate 7: ''
            '1 ListTeam findWhere offset3 sort members.contract.name fetch=[members:INNER]': 'B[lazy]', // Hibernate 7: 'null'
            '1 ListTeam findAllWhere max1 offset3 sort members.contract.name fetch=[members:INNER]': 'B[lazy]', // Hibernate 7: ''
            '1 ListTeam findByKind offset3 sort members.contract.name fetch=[members:INNER]': 'B[lazy]', // Hibernate 7: 'null'
            '1 ListTeam findAllByKind max1 offset3 sort members.contract.name fetch=[members:INNER]': 'B[lazy]', // Hibernate 7: ''
            '1 ListTeam findAllWhere sort members.contract.name fetch=[members:INNER]': 'A[a1,a2,a3]+B[b1]',
            '1 ListTeam findWhere offset0 sort members.contract.name fetch=[:]': 'A[lazy]',
            '1 ListTeam findAllWhere max1 offset0 sort members.contract.name fetch=[:]': 'A[lazy]',
            '1 ListTeam findByKind offset0 sort members.contract.name fetch=[:]': 'A[lazy]',
            '1 ListTeam findAllByKind max1 offset0 sort members.contract.name fetch=[:]': 'A[lazy]',
            '1 ListTeam findWhere offset1 sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]/, // Hibernate 7: 'A[lazy]', one of the alternatives
            '1 ListTeam findAllWhere max1 offset1 sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]/, // Hibernate 7: 'A[lazy]', one of the alternatives
            '1 ListTeam findByKind offset1 sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]/, // Hibernate 7: 'A[lazy]', one of the alternatives
            '1 ListTeam findAllByKind max1 offset1 sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]/, // Hibernate 7: 'A[lazy]', one of the alternatives
            '1 ListTeam findWhere offset2 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'B[lazy]'
            '1 ListTeam findAllWhere max1 offset2 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'B[lazy]'
            '1 ListTeam findByKind offset2 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'B[lazy]'
            '1 ListTeam findAllByKind max1 offset2 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'B[lazy]'
            '1 ListTeam findWhere offset3 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'null'
            '1 ListTeam findAllWhere max1 offset3 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: ''
            '1 ListTeam findByKind offset3 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: 'null'
            '1 ListTeam findAllByKind max1 offset3 sort members.contract.name fetch=[:]': 'A[lazy]', // Hibernate 7: ''
            '1 ListTeam findAllWhere sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+B[lazy]', // Hibernate 7: 'A[lazy]+B[lazy]'
            '1 ListTeam criteria get offset0 {join members; order members.contract.name}': 'A[null,null,a3]', // Hibernate 7: 'A[a1,a2,a3]'
            '1 ListTeam detached find offset0 join members sort': 'A[null,null,a3] T=5', // Hibernate 7: 'A[a1,a2,a3] T=3'
            '1 ListTeam criteria get offset1 {join members; order members.contract.name}': ~/A\[null,null,a3\]|C\[\]/, // Hibernate 7: 'C[]', one of the alternatives
            '1 ListTeam detached find offset1 join members sort': ~/(A\[null,null,a3\]|C\[\]) T=5/, // Hibernate 7: 'C[] T=3'
            '1 ListTeam criteria get offset2 {join members; order members.contract.name}': 'A[a1]', // Hibernate 7: 'B[b1]'
            '1 ListTeam detached find offset2 join members sort': 'A[a1] T=5', // Hibernate 7: 'B[b1] T=3'
            '2 BagTeam static list offset0 max MAX sort members.contract.name fetch=[members:join]': 'A[a1,a2,a3]+C[]+B[b1] T=3',
            '2 BagTeam criteria list offset0 max MAX sort members.contract.name fetchArg=[members:join]': 'A[a1,a2,a3]+C[]+A[a1,a2,a3]+A[a1,a2,a3]+B[b1] T=5', // Hibernate 7: 'A[a1,a2,a3]+C[]+B[b1] T=3'
            '2 BagTeam static list offset1 max MAX sort members.contract.name fetch=[members:join]': 'C[]+B[b1] T=3',
            '2 BagTeam criteria list offset1 max MAX sort members.contract.name fetchArg=[members:join]': ~/(A\[a1,a2,a3\]\+A\[a1,a2,a3\]\+A\[a1,a2,a3\]|C\[\]\+A\[a1,a2\]\+A\[a1,a2\])\+B\[b1\] T=5/, // Hibernate 7: 'C[]+B[b1] T=3'
            '2 BagTeam static list offset2 max MAX sort members.contract.name fetch=[members:join]': 'B[b1] T=3',
            '2 BagTeam criteria list offset2 max MAX sort members.contract.name fetchArg=[members:join]': 'A[a1,a2]+A[a1,a2]+B[b1] T=5', // Hibernate 7: 'B[b1] T=3'
            '2 BagTeam static list offset MAX max1 sort members.contract.name fetch=[members:join]': ' T=3',
            '2 BagTeam static list offset1 no max sort members.contract.name fetch=[members:join]': 'C[]+A[a1,a2]+B[b1]', // Hibernate 7: 'C[]+B[b1]'
            '2 BagTeam static list max0 sort members.contract.name fetch=[members:join]': ' T=3',
            '2 BagTeam static list max -1 sort members.contract.name fetch=[members:join]': 'A[a1,a2,a3]+C[]+B[b1] T=3', // Hibernate 7: 'ERR:IllegalArgumentException/IllegalArgumentException'
            '2 BagTeam static list offset0 max MAX sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2,a3]+C[]+B[b1] T=3',
            '2 BagTeam criteria list offset0 max MAX sort members.contract.name fetchArg=[members:LEFT]': 'C[lazy]+A[lazy]+A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'A[a1,a2,a3]+C[]+B[b1] T=3'
            '2 BagTeam static list offset1 max MAX sort members.contract.name fetch=[members:LEFT]': 'C[]+B[b1] T=3',
            '2 BagTeam criteria list offset1 max MAX sort members.contract.name fetchArg=[members:LEFT]': ~/[AC]\[lazy\]\+A\[lazy\]\+A\[lazy\]\+B\[lazy\] T=5/, // Hibernate 7: 'C[]+B[b1] T=3'
            '2 BagTeam static list offset2 max MAX sort members.contract.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 BagTeam criteria list offset2 max MAX sort members.contract.name fetchArg=[members:LEFT]': 'A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'B[b1] T=3'
            '2 BagTeam static list offset MAX max1 sort members.contract.name fetch=[members:LEFT]': ' T=3',
            '2 BagTeam static list offset1 no max sort members.contract.name fetch=[members:LEFT]': 'C[]+A[a1,a2]+B[b1]', // Hibernate 7: 'C[]+B[b1]'
            '2 BagTeam static list max0 sort members.contract.name fetch=[members:LEFT]': ' T=3',
            '2 BagTeam static list max -1 sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2,a3]+C[]+B[b1] T=3', // Hibernate 7: 'ERR:IllegalArgumentException/IllegalArgumentException'
            '2 BagTeam static list offset0 max MAX sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'A[lazy]+A[lazy]+B[lazy] T=3'
            '2 BagTeam criteria list offset0 max MAX sort members.contract.name fetchArg=[:]': 'A[lazy]+C[lazy]+A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'A[lazy]+A[lazy]+B[lazy] T=3'
            '2 BagTeam static list offset1 max MAX sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]\+A\[lazy\]\+A\[lazy\]\+B\[lazy\] T=5/, // Hibernate 7: 'A[lazy]+B[lazy] T=3'
            '2 BagTeam criteria list offset1 max MAX sort members.contract.name fetchArg=[:]': ~/[AC]\[lazy\]\+A\[lazy\]\+A\[lazy\]\+B\[lazy\] T=5/, // Hibernate 7: 'A[lazy]+B[lazy] T=3'
            '2 BagTeam static list offset2 max MAX sort members.contract.name fetch=[:]': 'A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'B[lazy] T=3'
            '2 BagTeam criteria list offset2 max MAX sort members.contract.name fetchArg=[:]': 'A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'B[lazy] T=3'
            '2 BagTeam static list offset MAX max1 sort members.contract.name fetch=[:]': ' T=5', // Hibernate 7: ' T=3'
            '2 BagTeam static list offset1 no max sort members.contract.name fetch=[:]': 'C[lazy]+A[lazy]+A[lazy]+B[lazy]', // Hibernate 7: 'A[lazy]+B[lazy]'
            '2 BagTeam static list max0 sort members.contract.name fetch=[:]': ' T=5', // Hibernate 7: ' T=3'
            '2 BagTeam static list max -1 sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'ERR:IllegalArgumentException/IllegalArgumentException'
            '2 ListTeam static list offset0 max MAX sort members.contract.name fetch=[members:join]': 'A[a1,a2,a3]+C[]+B[b1] T=3',
            '2 ListTeam criteria list offset0 max MAX sort members.contract.name fetchArg=[members:join]': 'A[a1,a2,a3]+C[]+A[a1,a2,a3]+A[a1,a2,a3]+B[b1] T=5', // Hibernate 7: 'A[a1,a2,a3]+C[]+B[b1] T=3'
            '2 ListTeam static list offset1 max MAX sort members.contract.name fetch=[members:join]': 'C[]+B[b1] T=3', // Hibernate 7: 'ERR:IllegalArgumentException/IllegalArgumentException'
            '2 ListTeam criteria list offset1 max MAX sort members.contract.name fetchArg=[members:join]': ~/(A\[a1,a2,a3\]\+A\[a1,a2,a3\]\+A\[a1,a2,a3\]|C\[\]\+A\[a1,a2\]\+A\[a1,a2\])\+B\[b1\] T=5/, // Hibernate 7: 'C[]+B[b1] T=3'
            '2 ListTeam static list offset2 max MAX sort members.contract.name fetch=[members:join]': 'B[b1] T=3', // Hibernate 7: 'ERR:IllegalArgumentException/IllegalArgumentException'
            '2 ListTeam criteria list offset2 max MAX sort members.contract.name fetchArg=[members:join]': 'A[a1,a2]+A[a1,a2]+B[b1] T=5', // Hibernate 7: 'B[b1] T=3'
            '2 ListTeam static list offset MAX max1 sort members.contract.name fetch=[members:join]': ' T=3',
            '2 ListTeam static list offset1 no max sort members.contract.name fetch=[members:join]': 'C[]+A[a1,a2]+B[b1]', // Hibernate 7: 'C[]+B[b1]'
            '2 ListTeam static list max0 sort members.contract.name fetch=[members:join]': ' T=3',
            '2 ListTeam static list max -1 sort members.contract.name fetch=[members:join]': 'A[a1,a2,a3]+C[]+B[b1] T=3', // Hibernate 7: 'ERR:IllegalArgumentException/IllegalArgumentException'
            '2 ListTeam static list offset0 max MAX sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2,a3]+C[]+B[b1] T=3',
            '2 ListTeam criteria list offset0 max MAX sort members.contract.name fetchArg=[members:LEFT]': 'C[lazy]+A[lazy]+A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'A[a1,a2,a3]+C[]+B[b1] T=3'
            '2 ListTeam static list offset1 max MAX sort members.contract.name fetch=[members:LEFT]': 'C[]+B[b1] T=3',
            '2 ListTeam criteria list offset1 max MAX sort members.contract.name fetchArg=[members:LEFT]': ~/[AC]\[lazy\]\+A\[lazy\]\+A\[lazy\]\+B\[lazy\] T=5/, // Hibernate 7: 'C[]+B[b1] T=3'
            '2 ListTeam static list offset2 max MAX sort members.contract.name fetch=[members:LEFT]': 'B[b1] T=3',
            '2 ListTeam criteria list offset2 max MAX sort members.contract.name fetchArg=[members:LEFT]': 'A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'B[b1] T=3'
            '2 ListTeam static list offset MAX max1 sort members.contract.name fetch=[members:LEFT]': ' T=3',
            '2 ListTeam static list offset1 no max sort members.contract.name fetch=[members:LEFT]': 'C[]+A[a1,a2]+B[b1]', // Hibernate 7: 'C[]+B[b1]'
            '2 ListTeam static list max0 sort members.contract.name fetch=[members:LEFT]': ' T=3',
            '2 ListTeam static list max -1 sort members.contract.name fetch=[members:LEFT]': 'A[a1,a2,a3]+C[]+B[b1] T=3', // Hibernate 7: 'ERR:IllegalArgumentException/IllegalArgumentException'
            '2 ListTeam static list offset0 max MAX sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'A[lazy]+A[lazy]+B[lazy] T=3'
            '2 ListTeam criteria list offset0 max MAX sort members.contract.name fetchArg=[:]': 'A[lazy]+C[lazy]+A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'A[lazy]+A[lazy]+B[lazy] T=3'
            '2 ListTeam static list offset1 max MAX sort members.contract.name fetch=[:]': ~/[AC]\[lazy\]\+A\[lazy\]\+A\[lazy\]\+B\[lazy\] T=5/, // Hibernate 7: 'A[lazy]+B[lazy] T=3'
            '2 ListTeam criteria list offset1 max MAX sort members.contract.name fetchArg=[:]': ~/[AC]\[lazy\]\+A\[lazy\]\+A\[lazy\]\+B\[lazy\] T=5/, // Hibernate 7: 'A[lazy]+B[lazy] T=3'
            '2 ListTeam static list offset2 max MAX sort members.contract.name fetch=[:]': 'A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'B[lazy] T=3'
            '2 ListTeam criteria list offset2 max MAX sort members.contract.name fetchArg=[:]': 'A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'B[lazy] T=3'
            '2 ListTeam static list offset MAX max1 sort members.contract.name fetch=[:]': ' T=5', // Hibernate 7: ' T=3'
            '2 ListTeam static list offset1 no max sort members.contract.name fetch=[:]': 'C[lazy]+A[lazy]+A[lazy]+B[lazy]', // Hibernate 7: 'A[lazy]+B[lazy]'
            '2 ListTeam static list max0 sort members.contract.name fetch=[:]': ' T=5', // Hibernate 7: ' T=3'
            '2 ListTeam static list max -1 sort members.contract.name fetch=[:]': 'A[lazy]+C[lazy]+A[lazy]+A[lazy]+B[lazy] T=5', // Hibernate 7: 'ERR:IllegalArgumentException/IllegalArgumentException'
            '3 BagTeam static list sort GString name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort String name fetch=[members:join]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 BagTeam static page2 sort GString name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 BagTeam static list sort GString name order asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort GString kind fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort String kind fetch=[members:join]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 BagTeam static page2 sort GString kind fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 BagTeam static list sort GString kind order asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort GString missing fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort String missing fetch=[members:join]': 'ERR:IllegalArgumentException/IllegalArgumentException:Invalid sort property', // Hibernate 7: the same exceptions, without the message
            '3 BagTeam static page2 sort GString missing fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 BagTeam static list sort GString missing order asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort GString members.name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort String members.name fetch=[members:join]': 'C[]+A[a1,a2,a3]+B[b1]',
            '3 BagTeam static page2 sort GString members.name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 BagTeam static list sort GString members.name order asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list no sort fetch=[members:join]': 'C[]+B[b1]+A[a1,a2,a3]',
            '3 BagTeam static list sort map GString key fetch=[members:join]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 BagTeam static list sort Integer fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class java.lang.Integer cannot be cast to class java.lang.String (java.lang.Integer and ja', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort StringBuilder name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class java.lang.StringBuilder cannot be cast to class java.lang.String (java.lang.StringBu', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort GString name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort String name fetch=[members:LEFT]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 BagTeam static page2 sort GString name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 BagTeam static list sort GString name order asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort GString kind fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort String kind fetch=[members:LEFT]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 BagTeam static page2 sort GString kind fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 BagTeam static list sort GString kind order asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort GString missing fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort String missing fetch=[members:LEFT]': 'ERR:IllegalArgumentException/IllegalArgumentException:Invalid sort property', // Hibernate 7: the same exceptions, without the message
            '3 BagTeam static page2 sort GString missing fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 BagTeam static list sort GString missing order asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort GString members.name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort String members.name fetch=[members:LEFT]': 'C[]+A[a1,a2,a3]+B[b1]',
            '3 BagTeam static page2 sort GString members.name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 BagTeam static list sort GString members.name order asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list no sort fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2,a3]',
            '3 BagTeam static list sort map GString key fetch=[members:LEFT]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 BagTeam static list sort Integer fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class java.lang.Integer cannot be cast to class java.lang.String (java.lang.Integer and ja', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort StringBuilder name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class java.lang.StringBuilder cannot be cast to class java.lang.String (java.lang.StringBu', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 BagTeam static list sort GString name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam static list sort String name fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '3 BagTeam static page2 sort GString name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy] T=3'
            '3 BagTeam static list sort GString name order asc fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam static list sort GString kind fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam static list sort String kind fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '3 BagTeam static page2 sort GString kind fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy] T=3'
            '3 BagTeam static list sort GString kind order asc fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam static list sort GString missing fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam static list sort String missing fetch=[:]': 'ERR:IllegalArgumentException/IllegalArgumentException:Invalid sort property', // Hibernate 7: the same exceptions, without the message
            '3 BagTeam static page2 sort GString missing fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy] T=3'
            '3 BagTeam static list sort GString missing order asc fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam static list sort GString members.name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam static list sort String members.name fetch=[:]': 'C[lazy]+A[lazy]+A[lazy]+A[lazy]+B[lazy]', // Hibernate 7: 'A[lazy]+A[lazy]+A[lazy]+B[lazy]'
            '3 BagTeam static page2 sort GString members.name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy] T=3'
            '3 BagTeam static list sort GString members.name order asc fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam static list no sort fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '3 BagTeam static list sort map GString key fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '3 BagTeam static list sort Integer fetch=[:]': 'ERR:ClassCastException/ClassCastException:class java.lang.Integer cannot be cast to class java.lang.String (java.lang.Integer and ja', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam static list sort StringBuilder name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class java.lang.StringBuilder cannot be cast to class java.lang.String (java.lang.StringBu', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 BagTeam criteria list sort GString name': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: the same exceptions, without the message
            '3 BagTeam finder sort GString name': 'A[lazy]+B[lazy]+C[lazy]',
            '3 BagTeam findAllWhere sort GString name fetch LEFT': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'A[a1,a2,a3]+B[b1]+C[]'
            '3 BagTeam findAllWhere sort GString name': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'A[lazy]+B[lazy]+C[lazy]'
            '3 ListTeam static list sort GString name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort String name fetch=[members:join]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 ListTeam static page2 sort GString name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 ListTeam static list sort GString name order asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort GString kind fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort String kind fetch=[members:join]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 ListTeam static page2 sort GString kind fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 ListTeam static list sort GString kind order asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort GString missing fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort String missing fetch=[members:join]': 'ERR:IllegalArgumentException/IllegalArgumentException:Invalid sort property', // Hibernate 7: the same exceptions, without the message
            '3 ListTeam static page2 sort GString missing fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 ListTeam static list sort GString missing order asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort GString members.name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort String members.name fetch=[members:join]': 'C[]+A[a1,a2,a3]+B[b1]',
            '3 ListTeam static page2 sort GString members.name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 ListTeam static list sort GString members.name order asc fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list no sort fetch=[members:join]': 'C[]+B[b1]+A[a1,a2,a3]',
            '3 ListTeam static list sort map GString key fetch=[members:join]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 ListTeam static list sort Integer fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class java.lang.Integer cannot be cast to class java.lang.String (java.lang.Integer and ja', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort StringBuilder name fetch=[members:join]': 'ERR:ClassCastException/ClassCastException:class java.lang.StringBuilder cannot be cast to class java.lang.String (java.lang.StringBu', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort GString name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort String name fetch=[members:LEFT]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 ListTeam static page2 sort GString name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 ListTeam static list sort GString name order asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort GString kind fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort String kind fetch=[members:LEFT]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 ListTeam static page2 sort GString kind fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 ListTeam static list sort GString kind order asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort GString missing fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort String missing fetch=[members:LEFT]': 'ERR:IllegalArgumentException/IllegalArgumentException:Invalid sort property', // Hibernate 7: the same exceptions, without the message
            '3 ListTeam static page2 sort GString missing fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 ListTeam static list sort GString missing order asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort GString members.name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort String members.name fetch=[members:LEFT]': 'C[]+A[a1,a2,a3]+B[b1]',
            '3 ListTeam static page2 sort GString members.name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1] T=3'
            '3 ListTeam static list sort GString members.name order asc fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list no sort fetch=[members:LEFT]': 'C[]+B[b1]+A[a1,a2,a3]',
            '3 ListTeam static list sort map GString key fetch=[members:LEFT]': 'A[a1,a2,a3]+B[b1]+C[]',
            '3 ListTeam static list sort Integer fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class java.lang.Integer cannot be cast to class java.lang.String (java.lang.Integer and ja', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort StringBuilder name fetch=[members:LEFT]': 'ERR:ClassCastException/ClassCastException:class java.lang.StringBuilder cannot be cast to class java.lang.String (java.lang.StringBu', // Hibernate 7: 'C[]+B[b1]+A[a1,a2,a3]'
            '3 ListTeam static list sort GString name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam static list sort String name fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '3 ListTeam static page2 sort GString name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy] T=3'
            '3 ListTeam static list sort GString name order asc fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam static list sort GString kind fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam static list sort String kind fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '3 ListTeam static page2 sort GString kind fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy] T=3'
            '3 ListTeam static list sort GString kind order asc fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam static list sort GString missing fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam static list sort String missing fetch=[:]': 'ERR:IllegalArgumentException/IllegalArgumentException:Invalid sort property', // Hibernate 7: the same exceptions, without the message
            '3 ListTeam static page2 sort GString missing fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy] T=3'
            '3 ListTeam static list sort GString missing order asc fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam static list sort GString members.name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam static list sort String members.name fetch=[:]': 'C[lazy]+A[lazy]+A[lazy]+A[lazy]+B[lazy]', // Hibernate 7: 'A[lazy]+A[lazy]+A[lazy]+B[lazy]'
            '3 ListTeam static page2 sort GString members.name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy] T=3'
            '3 ListTeam static list sort GString members.name order asc fetch=[:]': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam static list no sort fetch=[:]': 'C[lazy]+B[lazy]+A[lazy]',
            '3 ListTeam static list sort map GString key fetch=[:]': 'A[lazy]+B[lazy]+C[lazy]',
            '3 ListTeam static list sort Integer fetch=[:]': 'ERR:ClassCastException/ClassCastException:class java.lang.Integer cannot be cast to class java.lang.String (java.lang.Integer and ja', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam static list sort StringBuilder name fetch=[:]': 'ERR:ClassCastException/ClassCastException:class java.lang.StringBuilder cannot be cast to class java.lang.String (java.lang.StringBu', // Hibernate 7: 'C[lazy]+B[lazy]+A[lazy]'
            '3 ListTeam criteria list sort GString name': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: the same exceptions, without the message
            '3 ListTeam finder sort GString name': 'A[lazy]+B[lazy]+C[lazy]',
            '3 ListTeam findAllWhere sort GString name fetch LEFT': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'A[a1,a2,a3]+B[b1]+C[]'
            '3 ListTeam findAllWhere sort GString name': 'ERR:ClassCastException/ClassCastException:class org.codehaus.groovy.runtime.GStringImpl cannot be cast to class java.lang.String (or', // Hibernate 7: 'A[lazy]+B[lazy]+C[lazy]'
    ]

    private final Map<String, Closure> calls = [:]

    void setupSpec() {
        manager.configuration['grails.gorm.default.mapping'] = {
            id generator: 'identity'
        }
        manager.registerDomainClasses(RequestedJoinPagedFinderBagTeam, RequestedJoinPagedFinderBagMember, RequestedJoinPagedFinderListTeam, RequestedJoinPagedFinderListMember, RequestedJoinPagedFinderContract)
    }

    void setup() {
        RequestedJoinPagedFinderContract k1 = new RequestedJoinPagedFinderContract(name: 'k1').save(failOnError: true)
        RequestedJoinPagedFinderContract k2 = new RequestedJoinPagedFinderContract(name: 'k2').save(failOnError: true)
        RequestedJoinPagedFinderContract k3 = new RequestedJoinPagedFinderContract(name: 'k3').save(failOnError: true)
        [RequestedJoinPagedFinderBagTeam, RequestedJoinPagedFinderListTeam].each { Class d ->
            d.newInstance(name: 'A', kind: 'x').addToMembers(name: 'a1', contract: k1).addToMembers(name: 'a2', contract: k2).addToMembers(name: 'a3').save(failOnError: true)
            d.newInstance(name: 'B', kind: 'x').addToMembers(name: 'b1', contract: k3).save(failOnError: true)
            d.newInstance(name: 'C', kind: 'x').save(failOnError: true)
        }
        manager.session.flush()
        manager.session.clear()
    }

    private static String show(Object result) {
        (result instanceof Collection ? result : [result]).collect { it == null ? 'null' : "${it.name}[${Hibernate.isInitialized(it.members) ? it.members.collect { m -> m?.name }.sort().join(',') : 'lazy'}]" }.join('+') +
                (result instanceof PagedResultList ? " T=${result.totalCount}" : '')
    }

    private String attempt(Closure body) {
        String result
        try {
            result = String.valueOf(body.call())
        }
        catch (Throwable e) {
            Throwable root = e
            while (root.cause != null && root.cause != root) {
                root = root.cause
            }
            result = "ERR:${e.class.simpleName}/${root.class.simpleName}:${root.message?.take(90)}"
        }
        manager.session.clear()
        result
    }

    private void record(String key, Closure body) {
        calls[key] = body
    }

    private void calls1() {
        [RequestedJoinPagedFinderBagTeam, RequestedJoinPagedFinderListTeam].each { Class d ->
            String n = d.simpleName - 'RequestedJoinPagedFinder'
            [[members: 'join'], [members: JoinType.LEFT], [members: JoinType.INNER], [:]].each { Map f ->
                Map fa = f ? [fetch: f] : [:]
                [0, 1, 2, 3].each { int offset ->
                    record("1 $n findWhere offset$offset sort members.contract.name fetch=${f}") { show(d.findWhere([kind: 'x'], [offset: offset, sort: 'members.contract.name'] + fa)) }
                    record("1 $n findAllWhere max1 offset$offset sort members.contract.name fetch=${f}") { show(d.findAllWhere([kind: 'x'], [max: 1, offset: offset, sort: 'members.contract.name'] + fa)) }
                    record("1 $n findByKind offset$offset sort members.contract.name fetch=${f}") { show(d.findByKind('x', [offset: offset, sort: 'members.contract.name'] + fa)) }
                    record("1 $n findAllByKind max1 offset$offset sort members.contract.name fetch=${f}") { show(d.findAllByKind('x', [max: 1, offset: offset, sort: 'members.contract.name'] + fa)) }
                }
                record("1 $n findAllWhere sort members.contract.name fetch=${f}") { show(d.findAllWhere([kind: 'x'], [sort: 'members.contract.name'] + fa)) }
            }
            [0, 1, 2].each { int offset ->
                record("1 $n criteria get offset$offset {join members; order members.contract.name}") { show(d.createCriteria().get { join('members'); order('members.contract.name'); firstResult(offset); maxResults(1) }) }
                record("1 $n detached find offset$offset join members sort") { show(new DetachedCriteria(d).join('members').sort('members.contract.name').list(offset: offset, max: 1)) }
            }
        }
    }

    private void calls2() {
        [RequestedJoinPagedFinderBagTeam, RequestedJoinPagedFinderListTeam].each { Class d ->
            String n = d.simpleName - 'RequestedJoinPagedFinder'
            [[members: 'join'], [members: JoinType.LEFT], [:]].each { Map f ->
                Map fa = f ? [fetch: f] : [:]
                [0, 1, 2].each { int offset ->
                    record("2 $n static list offset$offset max MAX sort members.contract.name fetch=${f}") { show(d.list([offset: offset, max: Integer.MAX_VALUE, sort: 'members.contract.name'] + fa)) }
                    record("2 $n criteria list offset$offset max MAX sort members.contract.name fetchArg=${f}") { show(d.createCriteria().list([offset: offset, max: Integer.MAX_VALUE, sort: 'members.contract.name'] + fa) { }) }
                }
                record("2 $n static list offset MAX max1 sort members.contract.name fetch=${f}") { show(d.list([offset: Integer.MAX_VALUE, max: 1, sort: 'members.contract.name'] + fa)) }
                record("2 $n static list offset1 no max sort members.contract.name fetch=${f}") { show(d.list([offset: 1, sort: 'members.contract.name'] + fa)) }
                record("2 $n static list max0 sort members.contract.name fetch=${f}") { show(d.list([max: 0, sort: 'members.contract.name'] + fa)) }
                record("2 $n static list max -1 sort members.contract.name fetch=${f}") { show(d.list([max: -1, sort: 'members.contract.name'] + fa)) }
            }
        }
    }

    private void calls3() {
        [RequestedJoinPagedFinderBagTeam, RequestedJoinPagedFinderListTeam].each { Class d ->
            String n = d.simpleName - 'RequestedJoinPagedFinder'
            [[members: 'join'], [members: JoinType.LEFT], [:]].each { Map f ->
                Map fa = f ? [fetch: f] : [:]
                ['name', 'kind', 'missing', 'members.name'].each { String field ->
                    record("3 $n static list sort GString $field fetch=${f}") { show(d.list([sort: "${field}"] + fa)) }
                    record("3 $n static list sort String $field fetch=${f}") { show(d.list([sort: field] + fa)) }
                    record("3 $n static page2 sort GString $field fetch=${f}") { show(d.list([max: 2, sort: "${field}"] + fa)) }
                    record("3 $n static list sort GString $field order asc fetch=${f}") { show(d.list([sort: "${field}", order: 'asc'] + fa)) }
                }
                record("3 $n static list no sort fetch=${f}") { show(d.list(fa)) }
                record("3 $n static list sort map GString key fetch=${f}") { show(d.list([sort: [("${'name'}".toString()): 'asc']] + fa)) }
                record("3 $n static list sort Integer fetch=${f}") { show(d.list([sort: 5] + fa)) }
                record("3 $n static list sort StringBuilder name fetch=${f}") { show(d.list([sort: new StringBuilder('name')] + fa)) }
            }
            record("3 $n criteria list sort GString name") { show(d.createCriteria().list([sort: "${'name'}"]) { }) }
            record("3 $n finder sort GString name") { show(d.findAllByKind('x', [sort: "${'name'}"])) }
            record("3 $n findAllWhere sort GString name fetch LEFT") { show(d.findAllWhere([kind: 'x'], [sort: "${'name'}", fetch: [members: JoinType.LEFT]])) }
            record("3 $n findAllWhere sort GString name") { show(d.findAllWhere([kind: 'x'], [sort: "${'name'}"])) }
        }
    }

    private static List<String> keysOf(String prefix) {
        EXPECTED.keySet().findAll { String key -> key.startsWith(prefix) }.toList()
    }

    void 'every measured call is a row'() {
        when:
        calls1()
        calls2()
        calls3()

        then:
        calls.keySet() == EXPECTED.keySet()
        calls.size() == 336
    }

    void 'the offset of a finder that fetches the members and sorts by their contract goes through the teams: #key'() {
        given:
        calls1()

        expect: 'the sort joins the members and their contract with left joins, which keep the member without a contract and, unless the members are joined with an inner join, the team without members, and a page, with max or offset, that fetches the members with the join fetch mode fills them from the rows of the page only; on 8.0.x, where the sort joined the contract with an inner join, that team was left out and the fetched members lacked the member without a contract'
        EXPECTED[key] instanceof Pattern ? attempt(calls[key]) ==~ EXPECTED[key] : attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('1 ')
    }

    void 'a page with the largest max that fetches the members and sorts by their contract lists the teams after the offset: #key'() {
        given:
        calls2()

        expect: 'the sort joins the members and their contract with left joins, which keep the member without a contract and the team without members, and the totals count them, and a page, with max or offset, that fetches the members with the join fetch mode fills them from the rows of the page only; on 8.0.x, where the sort joined the contract with an inner join, they were left out, a join type and the fetch argument of a criteria list fetched nothing, so the page went through the members, and the static list with a fetch mode and an offset failed'
        EXPECTED[key] instanceof Pattern ? attempt(calls[key]) ==~ EXPECTED[key] : attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('2 ')
    }

    void 'a sort argument of a static list that is neither a String nor a Map applies the sort of the mapping: #key'() {
        given:
        calls3()

        expect: 'as on 8.0.x, where a join type fetched nothing'
        attempt(calls[key]) == EXPECTED[key]

        where:
        key << keysOf('3 ')
    }
}

@Entity
class RequestedJoinPagedFinderContract {
    String name
}

@Entity
class RequestedJoinPagedFinderBagTeam {
    String name
    String kind
    Collection<RequestedJoinPagedFinderBagMember> members
    static hasMany = [members: RequestedJoinPagedFinderBagMember]
    static mapping = {
        sort name: 'desc'
    }
}

@Entity
class RequestedJoinPagedFinderBagMember {
    String name
    RequestedJoinPagedFinderContract contract
    static belongsTo = [team: RequestedJoinPagedFinderBagTeam]
    static constraints = {
        contract nullable: true
    }
}

@Entity
class RequestedJoinPagedFinderListTeam {
    String name
    String kind
    List<RequestedJoinPagedFinderListMember> members
    static hasMany = [members: RequestedJoinPagedFinderListMember]
    static mapping = {
        sort name: 'desc'
    }
}

@Entity
class RequestedJoinPagedFinderListMember {
    String name
    RequestedJoinPagedFinderContract contract
    static belongsTo = [team: RequestedJoinPagedFinderListTeam]
    static constraints = {
        contract nullable: true
    }
}
