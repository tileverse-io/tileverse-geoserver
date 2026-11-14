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

import static java.util.Objects.requireNonNull;

import java.util.List;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.geoserver.catalog.Catalog;
import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.impl.ModificationProxy;
import org.geoserver.config.GeoServer;
import org.geoserver.config.GeoServerReinitializer;
import org.geoserver.security.password.ConfigurationPasswordEncryptionHelper;
import org.geotools.util.decorate.Wrapper;
import org.geotools.util.logging.Logging;

/**
 * Decrypts the secrets of the COG stores once GeoServer has loaded its catalog, at startup and after each reload.
 *
 * <p>GeoServer saves the secrets of a store encrypted, and decrypts them when it loads the catalog. Its data directory
 * loader decrypts the secrets of data stores only. Without this step, a COG store keeps its secrets encrypted in memory
 * after a restart: the object store rejects the requests signed with them, and saving the store fails.
 *
 * <p>A secret held in clear text is left as is. This step changes nothing once GeoServer decrypts coverage stores
 * itself.
 */
public class CogStoreSecretsDecrypter implements GeoServerReinitializer {

    private static final Logger LOGGER = Logging.getLogger(CogStoreSecretsDecrypter.class);

    private static final String COG_STORE_TYPE = "COG";

    /** Supplies GeoServer's decryption of store parameters, once the catalog has loaded. */
    private final Supplier<ConfigurationPasswordEncryptionHelper> encryptionHelper;

    /**
     * Creates the step decrypting the COG stores.
     *
     * @param encryptionHelper supplies GeoServer's decryption of store parameters, called once the catalog has loaded
     */
    public CogStoreSecretsDecrypter(Supplier<ConfigurationPasswordEncryptionHelper> encryptionHelper) {
        this.encryptionHelper = requireNonNull(encryptionHelper, "encryptionHelper cannot be null");
    }

    /** Decrypts the secrets of the COG stores in the catalog of {@code geoServer}. */
    @Override
    public void initialize(GeoServer geoServer) {
        ConfigurationPasswordEncryptionHelper helper = encryptionHelper.get();
        for (CoverageStoreInfo store : cogStoresOf(rawCatalogOf(geoServer))) {
            decrypt(store, helper);
        }
    }

    /**
     * The catalog under the wrappers of the GeoServer catalog. It holds the stores as loaded: a secured view may hide
     * some of them from the user running a reload.
     */
    private static Catalog rawCatalogOf(GeoServer geoServer) {
        Catalog catalog = geoServer.getCatalog();
        if (catalog instanceof Wrapper wrapper) {
            return wrapper.unwrap(Catalog.class);
        }
        return catalog;
    }

    private static List<CoverageStoreInfo> cogStoresOf(Catalog catalog) {
        return catalog.getCoverageStores().stream()
                .filter(store -> COG_STORE_TYPE.equals(store.getType()))
                .toList();
    }

    /**
     * Decrypts the secrets of {@code store} in the loaded store itself, without saving it. If a secret cannot be
     * decrypted, the store is disabled, as GeoServer does for data stores.
     */
    private static void decrypt(CoverageStoreInfo store, ConfigurationPasswordEncryptionHelper helper) {
        CoverageStoreInfo loaded = ModificationProxy.unwrap(store);
        try {
            helper.decode(loaded);
        } catch (RuntimeException e) {
            loaded.setEnabled(false);
            String message = "Cannot decrypt the secrets of the COG store '%s:%s'. Store disabled."
                    .formatted(loaded.getWorkspace().getName(), loaded.getName());
            LOGGER.log(Level.SEVERE, message, e);
        }
    }
}
