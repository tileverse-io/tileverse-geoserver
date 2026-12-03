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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.UnaryOperator;

import io.tileverse.geoserver.web.storage.migration.EnvironmentSetting;
import io.tileverse.geoserver.web.storage.migration.EnvironmentSetting.Origin;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;

/**
 * The settings of the imageio-ext library read by the community COG module from the environment variables and the
 * system properties of the server. The lookup follows the library: some settings are read from an environment variable
 * first, others from a system property first, and the other source is read under a converted name. The accessors return
 * the real values; only {@link #shown()} masks the secrets.
 *
 * <p>The S3 settings are read per alias: the scheme of the store location in upper case, S3, HTTP or HTTPS.
 */
public final class ImageioEnvironment {

    /** The aliases of the S3 settings, one per scheme accepted by the S3 range reader. */
    private static final List<String> ALIASES = List.of("S3", "HTTP", "HTTPS");

    private static final String HTTP_PROXY_HOST = "HTTP_PROXY_HOST";
    private static final String GOOGLE_HOST = "gs.reader.host";
    private static final String AZURE_ACCOUNT_NAME = "azure.reader.accountName";
    private static final String AZURE_ACCOUNT_KEY = "azure.reader.accountKey";
    private static final String AZURE_SAS_TOKEN = "azure.reader.sasToken";
    private static final String AZURE_SERVICE_URL = "azure.reader.serviceurl";

    /** Reads an environment variable by name, null when unset. */
    private final UnaryOperator<String> environmentVariables;

    /** Reads a system property by name, null when unset. */
    private final UnaryOperator<String> systemProperties;

    ImageioEnvironment(UnaryOperator<String> environmentVariables, UnaryOperator<String> systemProperties) {
        this.environmentVariables = environmentVariables;
        this.systemProperties = systemProperties;
    }

    /** The environment variables and system properties of this JVM. */
    public static ImageioEnvironment ofThisJvm() {
        return new ImageioEnvironment(System::getenv, System::getProperty);
    }

    Optional<EnvironmentSetting> awsUser(String alias) {
        return variableFirst(awsName(alias, "USER"));
    }

    Optional<EnvironmentSetting> awsPassword(String alias) {
        return variableFirst(awsName(alias, "PASSWORD"));
    }

    Optional<EnvironmentSetting> awsRegion(String alias) {
        return variableFirst(awsName(alias, "REGION"));
    }

    Optional<EnvironmentSetting> awsEndpoint(String alias) {
        return variableFirst(awsName(alias, "ENDPOINT"));
    }

    Optional<EnvironmentSetting> awsForcePathStyle(String alias) {
        return variableFirst(awsName(alias, "FORCE_PATH_STYLE"));
    }

    Optional<EnvironmentSetting> httpProxyHost() {
        return variableFirst(HTTP_PROXY_HOST);
    }

    Optional<EnvironmentSetting> googleHost() {
        return propertyFirst(GOOGLE_HOST);
    }

    Optional<EnvironmentSetting> azureAccountKey() {
        return variableFirst(AZURE_ACCOUNT_KEY);
    }

    Optional<EnvironmentSetting> azureSasToken() {
        return propertyFirst(AZURE_SAS_TOKEN);
    }

    Optional<EnvironmentSetting> azureServiceUrl() {
        return variableFirst(AZURE_SERVICE_URL);
    }

    Optional<EnvironmentSetting> azureAccountName() {
        return variableFirst(AZURE_ACCOUNT_NAME);
    }

    /** The settings of this class that are set, with the passwords, account keys and SAS tokens masked. */
    List<EnvironmentSetting> shown() {
        List<EnvironmentSetting> shown = new ArrayList<>();
        for (String alias : ALIASES) {
            awsUser(alias).ifPresent(shown::add);
            awsPassword(alias).map(ImageioEnvironment::masked).ifPresent(shown::add);
            awsRegion(alias).ifPresent(shown::add);
            awsEndpoint(alias).ifPresent(shown::add);
            awsForcePathStyle(alias).ifPresent(shown::add);
        }
        httpProxyHost().ifPresent(shown::add);
        googleHost().ifPresent(shown::add);
        azureAccountName().ifPresent(shown::add);
        azureAccountKey().map(ImageioEnvironment::masked).ifPresent(shown::add);
        azureSasToken().map(ImageioEnvironment::masked).ifPresent(shown::add);
        azureServiceUrl().ifPresent(shown::add);
        return List.copyOf(shown);
    }

    private static String awsName(String alias, String setting) {
        return "IIO_" + alias + "_AWS_" + setting;
    }

    /** The variable of that name, else the system property named by the name in lower case, with dots for "_". */
    private Optional<EnvironmentSetting> variableFirst(String name) {
        String propertyName = name.toLowerCase(Locale.ROOT).replace('_', '.');
        return variable(name).or(() -> property(propertyName));
    }

    /**
     * The system property of that name, else the variable named by the name in upper case, with "_" for "." and "-".
     */
    private Optional<EnvironmentSetting> propertyFirst(String name) {
        String upperCase = name.toUpperCase(Locale.ROOT);
        String variableName = upperCase.replace('.', '_').replace('-', '_');
        return property(name).or(() -> variable(variableName));
    }

    private Optional<EnvironmentSetting> variable(String name) {
        return setting(name, environmentVariables, Origin.ENVIRONMENT_VARIABLE);
    }

    private Optional<EnvironmentSetting> property(String name) {
        return setting(name, systemProperties, Origin.SYSTEM_PROPERTY);
    }

    private static Optional<EnvironmentSetting> setting(String name, UnaryOperator<String> source, Origin origin) {
        Optional<String> value = Optional.ofNullable(source.apply(name));
        return value.map(text -> new EnvironmentSetting(name, text, origin));
    }

    private static EnvironmentSetting masked(EnvironmentSetting setting) {
        return new EnvironmentSetting(setting.name(), MigrationPlan.MASK, setting.origin());
    }
}
