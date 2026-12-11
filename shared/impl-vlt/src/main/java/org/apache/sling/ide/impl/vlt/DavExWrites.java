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

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;

import javax.jcr.Node;
import javax.jcr.PropertyType;
import javax.jcr.RepositoryException;
import javax.jcr.Session;
import javax.jcr.ValueFactory;

import org.apache.jackrabbit.jcr2spi.SessionImpl;
import org.apache.jackrabbit.jcr2spi.hierarchy.NodeEntry;
import org.apache.jackrabbit.jcr2spi.state.ItemState;
import org.apache.jackrabbit.jcr2spi.state.NodeState;
import org.apache.jackrabbit.jcr2spi.state.PropertyState;
import org.apache.jackrabbit.jcr2spi.state.Status;
import org.apache.jackrabbit.spi.Name;
import org.apache.jackrabbit.spi.QNodeDefinition;
import org.apache.jackrabbit.spi.QPropertyDefinition;
import org.apache.jackrabbit.spi.QValue;
import org.apache.jackrabbit.spi.commons.name.NameConstants;
import org.apache.jackrabbit.spi.commons.value.AbstractQValue;
import org.apache.jackrabbit.spi.commons.value.QValueFactoryImpl;
import org.apache.jackrabbit.spi.commons.value.ValueFactoryQImpl;
import org.apache.sling.ide.impl.vlt.JcrCommand.Execution;

final class DavExWrites {

    private DavExWrites() {
    }

    /** Stages the type change and makes it visible to subsequent client-side checks. */
    static void setPrimaryType(Node node, String primaryType, Execution execution)
            throws RepositoryException {
        node.setPrimaryType(primaryType);
        Session session = node.getSession();
        if (session instanceof SessionImpl) {
            SessionImpl client = (SessionImpl) session;
            NodeState state = client.getHierarchyManager()
                    .getNodeState(client.getNamePathResolver().getQPath(node.getPath()));
            Name type = client.getNamePathResolver().getQName(primaryType);
            // JCR2SPI 2.20.6 stages the type change but still validates properties and ordering against the old type.
            state.merge(new PendingType(state, type), true);
            execution.retainRetypedNode(state);
            addAutoCreatedChildren(client, state, type, execution);
        }
    }

    // The server creates these children when it applies SetPrimaryType. Add only client-side entries,
    // not AddNode operations, so subsequent commands can address them in the same DAVEx request.
    private static void addAutoCreatedChildren(SessionImpl client, NodeState parent, Name primaryType,
            Execution execution) throws RepositoryException {
        NodeEntry entry = parent.getNodeEntry();
        QNodeDefinition[] children = client.getEffectiveNodeTypeProvider()
                .getEffectiveNodeType(new Name[] { primaryType }).getAutoCreateQNodeDefinitions();
        for (QNodeDefinition definition : children) {
            Name name = definition.getName();
            if (entry.getNodeEntry(name, 1, true) != null) {
                continue;
            }
            Name type = definition.getDefaultPrimaryType();
            NodeEntry child = entry.addNewNodeEntry(name, null, type, definition);
            child.setNodeEntries(Collections.emptyIterator());
            QPropertyDefinition primaryTypeDefinition = client.getItemDefinitionProvider()
                    .getQPropertyDefinition(type, NameConstants.JCR_PRIMARYTYPE, PropertyType.NAME, false);
            // Mark the entries as server-owned so the change log contains only actual client writes.
            PropertyState typeState = child.addNewPropertyEntry(NameConstants.JCR_PRIMARYTYPE, primaryTypeDefinition,
                    new QValue[] { client.getQValueFactory().create(type) }, PropertyType.NAME)
                    .getPropertyState();
            NodeState childState = child.getNodeState();
            typeState.setStatus(Status.EXISTING);
            childState.setStatus(Status.EXISTING);
            execution.retainPendingState(typeState);
            execution.retainPendingState(childState);
            addAutoCreatedChildren(client, childState, type, execution);
        }
    }

    static boolean isPendingAutoCreatedChild(Node child, Execution execution) throws RepositoryException {
        if (!execution.hasPendingStates() || !(execution.session instanceof SessionImpl)) {
            return false;
        }
        SessionImpl client = (SessionImpl) execution.session;
        ItemState state = client.getHierarchyManager()
                .getNodeState(client.getNamePathResolver().getQPath(child.getPath()));
        return execution.isPendingState(state);
    }

    // SetPrimaryType creates these properties on the server, but DAVEx does not expose them before save.
    static boolean isPendingProtectedProperty(Node node, String property, Execution execution)
            throws RepositoryException {
        if (!execution.hasPendingPrimaryTypes() || !(execution.session instanceof SessionImpl)) {
            return false;
        }
        SessionImpl client = (SessionImpl) execution.session;
        NodeState state = client.getHierarchyManager()
                .getNodeState(client.getNamePathResolver().getQPath(node.getPath()));
        if (!execution.hasPendingPrimaryType(state)) {
            return false;
        }
        Name name = client.getNamePathResolver().getQName(property);
        for (QPropertyDefinition definition : client.getEffectiveNodeTypeProvider()
                .getEffectiveNodeType(new Name[] { state.getNodeTypeName() }).getNamedQPropertyDefinitions(name)) {
            if (definition.isAutoCreated() && definition.isProtected()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Stages a binary property. Registers DAVEx values for disposal after the commit attempt.
     */
    static void setBinary(Node node, String property, InputStream input, List<QValue> binaries)
            throws IOException, RepositoryException {
        Session session = node.getSession();
        ValueFactory factory = session.getValueFactory();
        if (!(session instanceof SessionImpl) || !(factory instanceof ValueFactoryQImpl)) {
            node.setProperty(property, factory.createBinary(input));
            return;
        }
        QValue binary = new UploadValue(QValueFactoryImpl.getInstance().create(input));
        binaries.add(binary);
        node.setProperty(property, ((ValueFactoryQImpl) factory).createValue(binary));
    }

    private static final class PendingType extends NodeState {
        private PendingType(NodeState state, Name type) {
            // A detached merge source supplies only the primary type and leaves definition and mixins untouched.
            super(state.getNodeEntry(), type, state.getMixinTypeNames(), null, null, null);
        }
    }

    static final class UploadValue extends AbstractQValue {
        private static final long serialVersionUID = 1L;

        private final QValue binary;

        UploadValue(QValue binary) {
            super(binary, PropertyType.BINARY);
            this.binary = binary;
        }

        /** {@inheritDoc} */
        @Override
        public long getLength() throws RepositoryException {
            return binary.getLength();
        }

        /** {@inheritDoc} */
        @Override
        public InputStream getStream() {
            // DAVEx builds all multipart parts up front. Open the backing stream only if this part is read.
            return new InputStream() {
                private InputStream input;
                private boolean closed;

                private InputStream open() throws IOException {
                    if (closed) {
                        throw new IOException("DAVEx binary stream is closed");
                    }
                    if (input == null) {
                        try {
                            input = binary.getStream();
                        } catch (RepositoryException e) {
                            throw new IOException("Could not open staged DAVEx binary", e);
                        }
                    }
                    return input;
                }

                @Override
                public int read() throws IOException {
                    return open().read();
                }

                @Override
                public int read(byte[] bytes, int offset, int length) throws IOException {
                    return open().read(bytes, offset, length);
                }

                @Override
                public void close() throws IOException {
                    closed = true;
                    if (input != null) {
                        InputStream stream = input;
                        input = null;
                        stream.close();
                    }
                }
            };
        }

        /** {@inheritDoc} */
        @Override
        public void discard() {
            binary.discard();
        }
    }
}
