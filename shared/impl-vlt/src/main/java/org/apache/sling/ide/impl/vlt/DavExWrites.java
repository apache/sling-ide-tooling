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
import java.util.List;

import javax.jcr.Node;
import javax.jcr.PropertyType;
import javax.jcr.RepositoryException;
import javax.jcr.Session;
import javax.jcr.ValueFactory;

import org.apache.jackrabbit.jcr2spi.SessionImpl;
import org.apache.jackrabbit.jcr2spi.state.NodeState;
import org.apache.jackrabbit.spi.Name;
import org.apache.jackrabbit.spi.QValue;
import org.apache.jackrabbit.spi.commons.value.AbstractQValue;
import org.apache.jackrabbit.spi.commons.value.QValueFactoryImpl;
import org.apache.jackrabbit.spi.commons.value.ValueFactoryQImpl;

final class DavExWrites {

    private DavExWrites() {
    }

    /** Stages the type change and makes it visible to subsequent client-side checks. */
    static void setPrimaryType(Node node, String primaryType) throws RepositoryException {
        node.setPrimaryType(primaryType);
        Session session = node.getSession();
        if (session instanceof SessionImpl) {
            SessionImpl client = (SessionImpl) session;
            NodeState state = client.getHierarchyManager()
                    .getNodeState(client.getNamePathResolver().getQPath(node.getPath()));
            Name type = client.getNamePathResolver().getQName(primaryType);
            // JCR2SPI 2.20.6 stages the type change but still validates properties and ordering against the old type.
            state.merge(new PendingType(state, type), true);
        }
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
