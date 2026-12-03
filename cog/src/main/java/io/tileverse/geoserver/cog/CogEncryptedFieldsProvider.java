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

import java.util.Set;
import java.util.stream.Collectors;

import org.geoserver.catalog.StoreInfo;
import org.geoserver.security.password.EncryptedFieldsProvider;

import io.tileverse.storage.StorageParameter;
import io.tileverse.storage.spi.StorageProvider;

/**
 * Declares the password parameters of every registered {@link StorageProvider} as encrypted fields of COG coverage
 * stores: a saved store may switch backends, and GeoServer must know the secret fields before a backend is selected.
 */
public class CogEncryptedFieldsProvider implements EncryptedFieldsProvider {

    private static final String COG_STORE_TYPE = "COG";

    @Override
    public Set<String> getEncryptedFields(StoreInfo info) {
        if (info == null || !COG_STORE_TYPE.equals(info.getType())) {
            return Set.of();
        }
        return StorageProvider.getProviders().stream()
                .flatMap(provider -> provider.getParameters().stream())
                .filter(StorageParameter::password)
                .map(StorageParameter::key)
                .collect(Collectors.toUnmodifiableSet());
    }
}
