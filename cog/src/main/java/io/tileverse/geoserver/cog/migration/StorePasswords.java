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
package io.tileverse.geoserver.cog.migration;

import java.util.Set;

import org.geoserver.catalog.StoreInfo;
import org.geoserver.platform.GeoServerExtensions;
import org.geoserver.security.GeoServerSecurityManager;
import org.geoserver.security.password.ConfigurationPasswordEncryptionHelper;

/**
 * Decodes and encodes store passwords with the password encryption configured in GeoServer. The community module asks
 * GeoServer to encrypt the password of its stores, and GeoServer keeps it encrypted in memory.
 */
public interface StorePasswords {

    /** Keeps the text as it is, for tests. */
    StorePasswords NONE = new StorePasswords() {
        @Override
        public String decode(String stored) {
            return stored;
        }

        @Override
        public String encode(String plain) {
            return plain;
        }

        @Override
        public boolean encryptsOnSave(StoreInfo store, String parameter) {
            return false;
        }
    };

    /** The plain password, or the stored text unchanged when it is not encoded. */
    String decode(String stored);

    String encode(String plain);

    /**
     * Whether GeoServer encrypts the connection parameter when it saves the store. GeoServer encrypts the parameters
     * named by the providers of encrypted fields, such as the one of the community module.
     */
    boolean encryptsOnSave(StoreInfo store, String parameter);

    /**
     * The password encryption of GeoServer. The security manager is looked up when a password is decoded or encoded:
     * Spring may build the migration before the security manager.
     */
    static StorePasswords ofGeoServer() {
        return new StorePasswords() {
            @Override
            public String decode(String stored) {
                return encryptionHelper().decode(stored);
            }

            @Override
            public String encode(String plain) {
                return encryptionHelper().encode(plain);
            }

            @Override
            public boolean encryptsOnSave(StoreInfo store, String parameter) {
                Set<String> encryptedFields = encryptionHelper().getEncryptedFields(store);
                return encryptedFields.contains(parameter);
            }
        };
    }

    private static ConfigurationPasswordEncryptionHelper encryptionHelper() {
        GeoServerSecurityManager securityManager = GeoServerExtensions.bean(GeoServerSecurityManager.class);
        if (securityManager == null) {
            throw new IllegalStateException("GeoServer has no security manager to decode store passwords");
        }
        return securityManager.getConfigPasswordEncryptionHelper();
    }
}
