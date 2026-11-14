/*
 * (c) Copyright 2026 Multiversio LLC. All rights reserved.
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 2 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 */
package io.tileverse.geoserver.cog;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

import org.geoserver.catalog.Catalog;
import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.StoreInfo;
import org.geoserver.catalog.impl.AbstractCatalogDecorator;
import org.geoserver.catalog.impl.CatalogImpl;
import org.geoserver.catalog.impl.CoverageStoreInfoImpl;
import org.geoserver.catalog.impl.WorkspaceInfoImpl;
import org.geoserver.config.impl.GeoServerImpl;
import org.geoserver.security.password.ConfigurationPasswordEncryptionHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CogStoreSecretsDecrypterTest {

    private static final String SECRET_KEY = "storage.s3.aws-secret-access-key";
    private static final String ENCRYPTED = "crypt1:";
    private static final String BROKEN = "broken:";

    private final CatalogImpl catalog = new CatalogImpl();
    private final GeoServerImpl geoServer = new GeoServerImpl();
    private final WorkspaceInfoImpl workspace = new WorkspaceInfoImpl();
    private final CogStoreSecretsDecrypter decrypter = new CogStoreSecretsDecrypter(PrefixEncryption::new);

    @BeforeEach
    void addWorkspace() {
        workspace.setName("secrets");
        catalog.add(workspace);
        geoServer.setCatalog(catalog);
    }

    @Test
    void decryptsCogStoreSecrets() {
        addStore("orthophoto", "COG", SECRET_KEY, ENCRYPTED + "secret");

        decrypter.initialize(geoServer);

        assertThat(parameter("orthophoto", SECRET_KEY)).isEqualTo("secret");
    }

    @Test
    void leavesOtherStoreTypesAlone() {
        addStore("community", "GeoTIFF", "password", ENCRYPTED + "secret");

        decrypter.initialize(geoServer);

        assertThat(parameter("community", "password")).isEqualTo(ENCRYPTED + "secret");
    }

    @Test
    void disablesOnlyTheFailingStore() {
        addStore("broken", "COG", SECRET_KEY, BROKEN + "secret");
        addStore("orthophoto", "COG", SECRET_KEY, ENCRYPTED + "secret");

        decrypter.initialize(geoServer);

        assertThat(store("broken").isEnabled()).isFalse();
        assertThat(store("orthophoto").isEnabled()).isTrue();
        assertThat(parameter("orthophoto", SECRET_KEY)).isEqualTo("secret");
    }

    // A secured catalog may hide stores from the user running a reload.
    @Test
    void looksBehindCatalogWrappers() {
        addStore("orthophoto", "COG", SECRET_KEY, ENCRYPTED + "secret");
        geoServer.setCatalog(new StorelessCatalog(catalog));

        decrypter.initialize(geoServer);

        assertThat(parameter("orthophoto", SECRET_KEY)).isEqualTo("secret");
    }

    @Test
    void decryptsAgainOnReload() throws Exception {
        decrypter.initialize(geoServer);
        addStore("orthophoto", "COG", SECRET_KEY, ENCRYPTED + "secret");

        decrypter.reinitialize(geoServer);

        assertThat(parameter("orthophoto", SECRET_KEY)).isEqualTo("secret");
    }

    private void addStore(String name, String type, String key, String value) {
        CoverageStoreInfoImpl store = new CoverageStoreInfoImpl(catalog);
        store.setName(name);
        store.setType(type);
        store.setEnabled(true);
        store.setWorkspace(workspace);
        store.setURL("s3://cog/" + name + ".tif");
        store.getConnectionParameters().put(key, value);
        catalog.add(store);
    }

    private CoverageStoreInfo store(String name) {
        return catalog.getCoverageStoreByName(workspace, name);
    }

    private Serializable parameter(String storeName, String key) {
        return store(storeName).getConnectionParameters().get(key);
    }

    /**
     * Stands for GeoServer's decryption: a value starting with {@code crypt1:} decrypts to the rest of it, and a value
     * starting with {@code broken:} cannot be decrypted.
     */
    private static final class PrefixEncryption extends ConfigurationPasswordEncryptionHelper {

        PrefixEncryption() {
            super(null);
        }

        @Override
        public void decode(StoreInfo info) {
            for (Map.Entry<String, Serializable> parameter :
                    info.getConnectionParameters().entrySet()) {
                parameter.setValue(decrypted(parameter.getValue()));
            }
        }

        private static Serializable decrypted(Serializable value) {
            String text = String.valueOf(value);
            if (text.startsWith(BROKEN)) {
                throw new IllegalStateException("cannot decrypt " + text);
            }
            if (text.startsWith(ENCRYPTED)) {
                return text.substring(ENCRYPTED.length());
            }
            return value;
        }
    }

    /** A view of the catalog showing no coverage stores, as a secured catalog does for a user without access. */
    private static final class StorelessCatalog extends AbstractCatalogDecorator {

        StorelessCatalog(Catalog catalog) {
            super(catalog);
        }

        @Override
        public List<CoverageStoreInfo> getCoverageStores() {
            return List.of();
        }
    }
}
