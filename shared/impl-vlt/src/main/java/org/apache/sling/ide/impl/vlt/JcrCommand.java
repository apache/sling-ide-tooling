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
import java.io.PrintStream;
import java.lang.ref.Reference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import javax.jcr.Credentials;
import javax.jcr.Node;
import javax.jcr.NodeIterator;
import javax.jcr.Property;
import javax.jcr.PropertyIterator;
import javax.jcr.Repository;
import javax.jcr.RepositoryException;
import javax.jcr.Session;

import org.apache.jackrabbit.jcr2spi.state.ItemState;
import org.apache.jackrabbit.jcr2spi.state.NodeState;
import org.apache.jackrabbit.spi.QValue;
import org.apache.sling.ide.log.Logger;
import org.apache.sling.ide.transport.Command;
import org.apache.sling.ide.transport.CommandBatches;
import org.apache.sling.ide.transport.Repository.CommandExecutionFlag;
import org.apache.sling.ide.transport.RepositoryPath;
import org.apache.sling.ide.transport.ResourceProxy;
import org.apache.sling.ide.transport.Result;

public abstract class JcrCommand<T> implements Command<T> {

    private final Credentials credentials;
    private final Repository repository;
    private final RepositoryPath path;
    private final Logger logger;
    private final EnumSet<CommandExecutionFlag> flags;

    public JcrCommand(Repository repository, Credentials credentials, RepositoryPath path, Logger logger,
            CommandExecutionFlag... flags) {

        this.repository = repository;
        this.credentials = credentials;
        this.path = path;
        this.logger = logger;
        this.flags = EnumSet.noneOf(CommandExecutionFlag.class);
        this.flags.addAll(Arrays.asList(flags));
    }

    @Override
    public Result<T> execute() {

        Session session = null;
        List<QValue> binaries = new ArrayList<>();
        Execution execution = null;
        try {
            session = repository.login(credentials);

            execution = new Execution(session, binaries);
            T result = stage(execution);

            // Publish only after staging succeeds; never expose partially staged asset content.
            session.save();

            return JcrResult.success(result);
        } catch (RepositoryException | IOException e) {
            return failure(e);
        } finally {
            try {
                if (session != null) {
                    // Logout discards transient changes if staging or saving failed.
                    session.logout();
                }
            } finally {
                binaries.forEach(QValue::discard);
                // Jackrabbit's hierarchy holds these unsaved states through soft references only.
                Reference.reachabilityFence(execution);
            }
        }
    }

    Result<T> failure(Exception cause) {
        return JcrResult.failure(cause);
    }

    /**
     * Stages work in a caller-owned session without saving or logging out.
     *
     * @param execution the session and resources shared by this commit
     * @return the command result, before the caller commits
     * @throws RepositoryException if the repository rejects the operation
     * @throws IOException if command input cannot be read
     */
    protected T stage(Execution execution) throws RepositoryException, IOException {
        return execute0(execution.session);
    }

    /**
     * Stages work for commands that need only the session, not commit-scoped resources.
     * Implement this method or {@link #stage(Execution)}, but never save or log out here.
     */
    protected T execute0(Session session) throws RepositoryException, IOException {
        throw new UnsupportedOperationException("Command must implement staging: " + getClass().getName());
    }

    /** Keeps commit-scoped resources alive while commands share the same session. */
    protected static final class Execution {
        final Session session;
        final List<QValue> binaries;
        private Set<ItemState> pendingStates;
        private Set<NodeState> retypedNodes;

        private Execution(Session session, List<QValue> binaries) {
            this.session = session;
            this.binaries = binaries;
        }

        void retainPendingState(ItemState state) {
            if (pendingStates == null) {
                pendingStates = Collections.newSetFromMap(new IdentityHashMap<>());
            }
            pendingStates.add(state);
        }

        boolean hasPendingStates() {
            return pendingStates != null;
        }

        boolean isPendingState(ItemState state) {
            return pendingStates != null && pendingStates.contains(state);
        }

        void retainRetypedNode(NodeState state) {
            if (retypedNodes == null) {
                retypedNodes = Collections.newSetFromMap(new IdentityHashMap<>());
            }
            retypedNodes.add(state);
        }

        boolean hasPendingPrimaryTypes() {
            return retypedNodes != null || hasPendingStates();
        }

        boolean hasPendingPrimaryType(NodeState state) {
            return (retypedNodes != null && retypedNodes.contains(state)) || isPendingState(state);
        }
    }

    /** Checks identity so only commands from the same repository and login context can share a session. */
    boolean usesSameLogin(Repository repository, Credentials credentials) {
        return this.repository == repository && this.credentials == credentials;
    }

    /**
     * Groups file and metadata commands under the node owning their outermost jcr:content.
     *
     * @return the content aggregate root, or {@code null} for commands outside an aggregate
     */
    @Override
    public RepositoryPath getBatchRoot() {
        return CommandBatches.enclosingContentRoot(path);
    }

    @Override
    public RepositoryPath getPath() {
        return path;
    }

    protected Logger getLogger() {
        return logger;
    }

    @Override
    public Set<CommandExecutionFlag> getFlags() {
        return Collections.unmodifiableSet(flags);
    }
    
    @Override
    public Kind getKind() {
        return null;
    }

    protected ResourceProxy nodeToResource(Node node) throws RepositoryException {
    
        ResourceProxy resource = new ResourceProxy(new RepositoryPath(node.getPath()));
        resource.addAdapted(Node.class, node);

        PropertyIterator properties = node.getProperties();
        while (properties.hasNext()) {
            Property property = properties.nextProperty();
            String propertyName = property.getName();
            Object propertyValue = ConversionUtils.getPropertyValue(property);
    
            if (propertyValue != null) {
                resource.addProperty(propertyName, propertyValue);
            }
        }
    
        return resource;
    
    }

    /**
     * Recursively prints this node and all its children
     * 
     * <p>
     * Only the node name and the primary node type are printed, with children being indented
     * 
     * @param node the node to start at
     * @param ps the stream to print to
     * @throws RepositoryException
     */
    protected void dumpNode(Node node, PrintStream ps) throws RepositoryException {

        printNode(node, ps);
        writeChildren(node, 1, ps);
    }

    private void printNode(Node node, PrintStream ps) throws RepositoryException {

        ps.println(node.getName() + " [" + node.getPrimaryNodeType().getName() + "]");
    }

    private void writeChildren(Node parent, int depth, PrintStream ps) throws RepositoryException {

        for (NodeIterator it = parent.getNodes(); it.hasNext();) {
            for (int i = 0; i < depth; i++) {
                ps.append(' ');
            }
            Node child = it.nextNode();
            printNode(child, ps);
            writeChildren(child, depth + 1, ps);
        }
    }
}
