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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import javax.jcr.Credentials;
import javax.jcr.Repository;
import javax.jcr.RepositoryException;

import org.apache.sling.ide.log.Logger;
import org.apache.sling.ide.transport.Command;
import org.apache.sling.ide.transport.RepositoryPath;
import org.apache.sling.ide.transport.Result;

final class JcrBatchCommand extends JcrCommand<Void> {

    private final List<JcrCommand<?>> commands;
    private final RepositoryPath target;

    JcrBatchCommand(Repository repository, Credentials credentials, List<Command<?>> commands, Logger logger) {
        super(Objects.requireNonNull(repository, "repository"), Objects.requireNonNull(credentials, "credentials"),
                null, Objects.requireNonNull(logger, "logger"));
        Objects.requireNonNull(commands, "commands");
        this.commands = new ArrayList<>(commands.size());
        for (Command<?> command : commands) {
            if (!(command instanceof JcrCommand<?>) || !((JcrCommand<?>) command).usesSameLogin(repository, credentials)) {
                throw new IllegalArgumentException("Cannot batch command from another repository or execution context: "
                        + (command == null ? "null" : command.getPath()));
            }
            this.commands.add((JcrCommand<?>) command);
        }
        target = batchTarget(this.commands);
    }

    private static RepositoryPath batchTarget(List<JcrCommand<?>> commands) {
        if (commands.size() == 1) {
            return commands.get(0).getPath();
        }
        RepositoryPath target = null;
        for (JcrCommand<?> command : commands) {
            RepositoryPath path = command.getBatchRoot();
            if (path == null) {
                path = command.getPath();
            }
            if (path != null) {
                if (target == null) {
                    target = path;
                } else {
                    while (!target.equals(path) && !target.isAncestor(path)) {
                        target = target.getParent();
                    }
                }
            }
        }
        return target;
    }

    /**
     * @return the target path or common content root, if the group has a path
     */
    @Override
    public RepositoryPath getPath() {
        return target;
    }

    @Override
    Result<Void> failure(Exception cause) {
        String location = target == null ? "publication batch" : target.asString();
        return JcrResult.failure(new RepositoryException("Failed publishing " + location + ": " + cause.getMessage(),
                cause));
    }

    @Override
    protected Void stage(Execution execution) throws RepositoryException {
        for (JcrCommand<?> command : commands) {
            try {
                // Members share the batch session; executing them separately would save each one.
                command.stage(execution);
            } catch (RepositoryException | IOException e) {
                throw new RepositoryException("Failed publishing path=" + command.getPath() + ": " + e.getMessage(), e);
            }
        }
        return null;
    }
}
