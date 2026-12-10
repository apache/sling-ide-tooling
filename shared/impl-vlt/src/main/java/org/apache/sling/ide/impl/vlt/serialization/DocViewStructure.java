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
package org.apache.sling.ide.impl.vlt.serialization;

import java.io.IOException;
import java.io.InputStream;

import javax.jcr.NamespaceRegistry;
import javax.jcr.PropertyType;
import javax.jcr.RepositoryException;
import javax.xml.XMLConstants;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParser;
import javax.xml.parsers.SAXParserFactory;

import org.apache.jackrabbit.spi.commons.name.NameConstants;
import org.apache.jackrabbit.vault.fs.impl.io.DocViewSAXHandler;
import org.apache.jackrabbit.vault.util.DocViewProperty2;
import org.apache.sling.ide.transport.RepositoryPath;
import org.apache.sling.ide.transport.ResourceProxy;
import org.xml.sax.Attributes;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.AttributesImpl;

final class DocViewStructure {

    private DocViewStructure() {
    }

    static ResourceProxy read(RepositoryPath path, InputStream input) throws IOException {
        ResourceProxyParserHandler output = new ResourceProxyParserHandler();
        DocViewSAXHandler handler = new DocViewSAXHandler(output, path.asString(), null) {
            @Override
            public void startElement(String uri, String localName, String qualifiedName, Attributes attributes)
                    throws SAXException {
                AttributesImpl structure = new AttributesImpl();
                for (int i = 0; i < attributes.getLength(); i++) {
                    if (!"CDATA".equals(attributes.getType(i))) {
                        continue;
                    }
                    if (NamespaceRegistry.NAMESPACE_JCR.equals(attributes.getURI(i))
                            && "primaryType".equals(attributes.getLocalName(i))) {
                        // Sidecar selection needs the primary type, not just property presence.
                        structure.addAttribute(attributes.getURI(i), attributes.getLocalName(i),
                                attributes.getQName(i), attributes.getType(i), attributes.getValue(i));
                    } else if (structure.getIndex("covered") < 0 && contributesCoverage(attributes.getValue(i))) {
                        // One marker is enough to distinguish an inline write from a child reference.
                        structure.addAttribute("", "covered", "covered", "CDATA", "true");
                    }
                }
                super.startElement(uri, localName, qualifiedName, structure);
            }
        };
        try {
            SAXParserFactory factory = SAXParserFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            // Match FileVault's internal declaration support, with bounded entity expansion and no external access.
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            SAXParser parser = factory.newSAXParser();
            parser.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            parser.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            parser.parse(input, handler);
            return output.getRoot();
        } catch (ParserConfigurationException | SAXException | IllegalArgumentException e) {
            throw new IOException("Could not read DocView structure at " + path.asString(), e);
        }
    }

    // Match the full parser: binary placeholders and invalid scalar dates do not supply a property value.
    private static boolean contributesCoverage(String value) throws SAXException {
        if (value.startsWith("{Binary}") || value.startsWith("{BinaryRef}")) {
            return false;
        }
        if (!value.startsWith("{" + PropertyType.TYPENAME_DATE + "}")) {
            return true;
        }
        try {
            DocViewProperty2 date = DocViewProperty2.parse(NameConstants.JCR_CREATED, value);
            return ResourceProxyParserHandler.TypeHint.convertDocViewPropertyToTypedValue(date) != null;
        } catch (RepositoryException e) {
            throw new SAXException(e);
        }
    }
}
