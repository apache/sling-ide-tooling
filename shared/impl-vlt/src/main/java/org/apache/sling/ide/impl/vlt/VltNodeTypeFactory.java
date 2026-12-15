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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.jcr.RepositoryException;
import javax.jcr.nodetype.NodeDefinition;
import javax.jcr.nodetype.NodeType;
import javax.jcr.nodetype.NodeTypeIterator;
import javax.jcr.nodetype.NodeTypeManager;
import javax.jcr.nodetype.PropertyDefinition;

public class VltNodeTypeFactory {

    private final Map<String, VltNodeType> nodeTypes = new HashMap<>();

    Map<String, VltNodeType> getNodeTypes() {
        return nodeTypes;
    }

    public VltNodeType getNodeType(String name) {
        return nodeTypes.get(name);
    }

    void init(NodeTypeManager manager) throws RepositoryException {
        // DAVEx can lose same-name siblings when walking /jcr:system/jcr:nodeTypes as content.
        NodeTypeIterator types = manager.getAllNodeTypes();
        List<NodeType> definitions = new ArrayList<>();
        while (types.hasNext()) {
            NodeType type = types.nextNodeType();
            String name = type.getName();
            definitions.add(type);
            nodeTypes.put(name, new VltNodeType(name));
        }

        // Copy definitions before logout: Eclipse uses this registry after the JCR session is closed.
        Map<String, Set<String>> primaryTypesBySupertype = new HashMap<>();
        for (NodeType type : definitions) {
            VltNodeType snapshot = getNodeType(type.getName());
            snapshot.setMixin(type.isMixin());
            snapshot.setAbstract(type.isAbstract());
            snapshot.setQueryable(type.isQueryable());
            snapshot.setHasOrderableChildNodes(type.hasOrderableChildNodes());
            snapshot.setPrimaryItemName(type.getPrimaryItemName());
            String[] declaredSupertypeNames = type.getDeclaredSupertypeNames();
            snapshot.setDeclaredSupertypeNames(declaredSupertypeNames);
            snapshot.setDeclaredSupertypes(resolveTypes(declaredSupertypeNames));
            snapshot.setSupertypes(Arrays.stream(type.getSupertypes()).map(NodeType::getName)
                    .map(this::getNodeType).toArray(NodeType[]::new));
            snapshot.setDeclaredPropertyDefinitions(copyProperties(type.getDeclaredPropertyDefinitions()));
            snapshot.setPropertyDefinitions(copyProperties(type.getPropertyDefinitions()));
            snapshot.setDeclaredChildNodeDefinitions(copyChildren(type.getDeclaredChildNodeDefinitions()));
            snapshot.setChildNodeDefinitions(copyChildren(type.getChildNodeDefinitions()));

            if (!snapshot.isMixin()) {
                String name = snapshot.getName();
                primaryTypesBySupertype.computeIfAbsent(name, key -> new HashSet<>()).add(name);
                for (NodeType supertype : snapshot.getSupertypes()) {
                    primaryTypesBySupertype.computeIfAbsent(supertype.getName(), key -> new HashSet<>()).add(name);
                }
            }
        }

        for (VltNodeType type : nodeTypes.values()) {
            Set<String> allowed = new HashSet<>();
            for (NodeDefinition definition : type.getDeclaredChildNodeDefinitions()) {
                for (String requiredType : definition.getRequiredPrimaryTypeNames()) {
                    allowed.addAll(primaryTypesBySupertype.getOrDefault(requiredType, Set.of()));
                }
            }
            type.setAllowedPrimaryChildNodeTypes(allowed);
        }
    }

    private NodeType[] resolveTypes(String[] names) {
        return Arrays.stream(names).map(this::getNodeType).toArray(NodeType[]::new);
    }

    private NodeDefinition[] copyChildren(NodeDefinition[] definitions) {
        return Arrays.stream(definitions).map(definition -> {
            String[] requiredTypes = definition.getRequiredPrimaryTypeNames();
            String defaultType = definition.getDefaultPrimaryTypeName();
            VltNodeDefinition copy = new VltNodeDefinition();
            copy.setDeclaringNodeType(getNodeType(definition.getDeclaringNodeType().getName()));
            copy.setName(definition.getName());
            copy.setOnParentVersion(definition.getOnParentVersion());
            copy.setAutoCreated(definition.isAutoCreated());
            copy.setMandatory(definition.isMandatory());
            copy.setProtected(definition.isProtected());
            copy.setAllowsSameNameSiblings(definition.allowsSameNameSiblings());
            copy.setRequiredPrimaryTypeNames(requiredTypes);
            copy.setRequiredPrimaryTypes(resolveTypes(requiredTypes));
            copy.setDefaultPrimaryTypeName(defaultType);
            copy.setDefaultPrimaryType(getNodeType(defaultType));
            return copy;
        }).toArray(NodeDefinition[]::new);
    }

    private PropertyDefinition[] copyProperties(PropertyDefinition[] definitions) {
        return Arrays.stream(definitions).map(definition -> {
            VltPropertyDefinition copy = new VltPropertyDefinition();
            copy.setDeclaringNodeType(getNodeType(definition.getDeclaringNodeType().getName()));
            copy.setName(definition.getName());
            copy.setOnParentVersion(definition.getOnParentVersion());
            copy.setAutoCreated(definition.isAutoCreated());
            copy.setMandatory(definition.isMandatory());
            copy.setProtected(definition.isProtected());
            copy.setAvailableQueryOperators(definition.getAvailableQueryOperators());
            copy.setDefaultValues(definition.getDefaultValues());
            copy.setRequiredType(definition.getRequiredType());
            copy.setValueConstraints(definition.getValueConstraints());
            copy.setFullTextSearchable(definition.isFullTextSearchable());
            copy.setMultiple(definition.isMultiple());
            copy.setQueryOrderable(definition.isQueryOrderable());
            return copy;
        }).toArray(PropertyDefinition[]::new);
    }
}
