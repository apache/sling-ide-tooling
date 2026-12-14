/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.sling.ide.impl.vlt;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.junit.Assert.assertThat;

import java.util.Arrays;
import java.util.stream.Collectors;

import javax.jcr.PropertyType;
import javax.jcr.Session;
import javax.jcr.nodetype.NodeDefinition;
import javax.jcr.nodetype.NodeType;
import javax.jcr.nodetype.PropertyDefinition;

import org.junit.Rule;
import org.junit.Test;

public class VltNodeTypeRegistryTest {

    @Rule
    public final RepositoryManager repositoryManager = new RepositoryManager();

    @Test
    public void retainsDefinitionsThatDavExTreeTraversalCanLose() throws Exception {
        VltNodeTypeRegistry registry = loadRegistry();

        // DAVEx traversal collapsed the two jcr:propertyDefinition siblings under mix:lifecycle.
        NodeType lifecycle = registry.getNodeType("mix:lifecycle");
        assertThat(Arrays.stream(lifecycle.getDeclaredPropertyDefinitions()).map(PropertyDefinition::getName)
                .collect(Collectors.toList()), containsInAnyOrder("jcr:lifecyclePolicy", "jcr:currentLifecycleState"));
        for (PropertyDefinition definition : lifecycle.getPropertyDefinitions()) {
            assertThat(definition.isProtected(), is(true));
            assertThat(definition.getDeclaringNodeType(), is(lifecycle));
        }

        NodeType versionHistory = registry.getNodeType("nt:versionHistory");
        assertThat(Arrays.stream(versionHistory.getDeclaredChildNodeDefinitions()).map(NodeDefinition::getName)
                .collect(Collectors.toList()), containsInAnyOrder("jcr:rootVersion", "jcr:versionLabels", "*"));
    }

    @Test
    public void preservesInheritedPropertyMetadataAndAllowedPrimaryTypes() throws Exception {
        VltNodeTypeRegistry registry = loadRegistry();

        NodeType orderedFolder = registry.getNodeType("sling:OrderedFolder");
        assertThat(orderedFolder.hasOrderableChildNodes(), is(true));
        assertThat(Arrays.stream(orderedFolder.getPropertyDefinitions())
                .filter(definition -> "jcr:primaryType".equals(definition.getName()))
                .map(PropertyDefinition::getRequiredType).collect(Collectors.toList()), hasItems(PropertyType.NAME));
        assertThat(registry.getAllowedPrimaryChildNodeTypes("nt:folder"),
                hasItems("nt:file", "nt:folder", "sling:Folder", "sling:OrderedFolder"));
        assertThat(registry.getAllowedPrimaryChildNodeTypes("nt:folder"), not(hasItems("sling:HierarchyNode")));
    }

    private VltNodeTypeRegistry loadRegistry() throws Exception {
        VltNodeTypeFactory factory = new VltNodeTypeFactory();
        Session session = repositoryManager.createAdminSession();
        try {
            factory.init(session.getWorkspace().getNodeTypeManager());
        } finally {
            session.logout();
        }
        return new VltNodeTypeRegistry(factory.getNodeTypes());
    }
}
