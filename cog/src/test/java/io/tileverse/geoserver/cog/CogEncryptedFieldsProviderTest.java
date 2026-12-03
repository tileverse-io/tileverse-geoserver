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

import java.util.Set;

import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.impl.CoverageStoreInfoImpl;
import org.junit.jupiter.api.Test;

/** Pins which connection parameters {@link CogEncryptedFieldsProvider} marks for encryption, per store type. */
class CogEncryptedFieldsProviderTest {

    private final CogEncryptedFieldsProvider provider = new CogEncryptedFieldsProvider();

    @Test
    void reportsEveryPasswordStorageParameterForACogStore() {
        CoverageStoreInfo storeInfo = storeOfType("COG");

        Set<String> encryptedFields = provider.getEncryptedFields(storeInfo);

        assertThat(encryptedFields).isNotEmpty();
        assertThat(encryptedFields).allSatisfy(key -> assertThat(key).startsWith("storage."));
    }

    @Test
    void reportsNoFieldsForAnotherStoreType() {
        CoverageStoreInfo storeInfo = storeOfType("GeoTIFF");

        Set<String> encryptedFields = provider.getEncryptedFields(storeInfo);

        assertThat(encryptedFields).isEmpty();
    }

    private static CoverageStoreInfo storeOfType(String type) {
        CoverageStoreInfo storeInfo = new CoverageStoreInfoImpl(null);
        storeInfo.setType(type);
        return storeInfo;
    }
}
