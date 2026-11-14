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
package io.tileverse.geoserver.cog.config;

import java.util.function.Supplier;

import org.geoserver.platform.ModuleStatus;
import org.geoserver.platform.ModuleStatusImpl;
import org.geoserver.security.GeoServerSecurityManager;
import org.geoserver.security.password.ConfigurationPasswordEncryptionHelper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.tileverse.geoserver.cog.CogCoverageReaderInputObjectConverter;
import io.tileverse.geoserver.cog.CogEncryptedFieldsProvider;
import io.tileverse.geoserver.cog.CogStoreSecretsDecrypter;

/**
 * Registers the COG store beans needed outside the web UI: the module status listed on the Server Status page, the
 * reader input converter supplying the storage parameters of each store, the encrypted fields declaration for its
 * secrets, and the decryption of these secrets once the catalog has loaded. The edit panel lives in
 * {@link CogWebConfiguration}.
 *
 * <p>GeoServer Cloud imports this class in every service opening coverage readers or saving stores; vanilla GeoServer
 * loads it through the plugin's {@code applicationContext.xml}.
 *
 * <p>Bean names use the {@code tileverseCog} prefix because the gs-cog community module registers its own
 * {@code cogEncryptedFieldsProvider}, and both modules load side by side in GeoServer Cloud, where a shared name would
 * silently replace one definition with the other.
 */
@Configuration(proxyBeanMethods = false)
public class CogConfiguration {

    @Bean
    ModuleStatusImpl tileverseCogModuleStatus() {
        ModuleStatusImpl status = new ModuleStatusImpl();
        status.setModule("tileverse-geoserver-cog");
        status.setName("COG Coverage Store");
        status.setCategory(ModuleStatus.Category.COMMUNITY);
        status.setAvailable(true);
        status.setEnabled(true);
        return status;
    }

    @Bean
    CogCoverageReaderInputObjectConverter tileverseCogCoverageReaderInputObjectConverter() {
        return new CogCoverageReaderInputObjectConverter();
    }

    @Bean
    CogEncryptedFieldsProvider tileverseCogEncryptedFieldsProvider() {
        return new CogEncryptedFieldsProvider();
    }

    @Bean
    CogStoreSecretsDecrypter tileverseCogStoreSecretsDecrypter(
            ObjectProvider<GeoServerSecurityManager> securityManager) {
        Supplier<ConfigurationPasswordEncryptionHelper> encryptionHelper =
                () -> securityManager.getObject().getConfigPasswordEncryptionHelper();
        return new CogStoreSecretsDecrypter(encryptionHelper);
    }
}
