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

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import io.tileverse.geoserver.web.storage.migration.EnvironmentSetting;
import io.tileverse.geoserver.web.storage.migration.MigrationNote;
import io.tileverse.geoserver.web.storage.migration.MigrationOptions;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;

/**
 * Translates a store of the community COG module into a COG store. The community store reads through a range reader of
 * imageio-ext, configured by the store and by the environment of the server; the COG store takes the same settings as
 * {@code storage.*} parameters. The settings of the environment are copied into the store because the COG store does
 * not read them. Target values are text, as GeoServer persists them.
 */
final class CogTranslation {

    static final String TARGET_TYPE = "COG";

    static final String PROVIDER = "storage.provider";
    static final String HTTP_USERNAME = "storage.http.username";
    static final String HTTP_PASSWORD = "storage.http.password";
    static final String S3_REGION = "storage.s3.region";
    static final String S3_ENDPOINT = "storage.s3.endpoint";
    static final String S3_FORCE_PATH_STYLE = "storage.s3.force-path-style";
    static final String S3_ANONYMOUS = "storage.s3.anonymous";
    static final String S3_ACCESS_KEY = "storage.s3.aws-access-key-id";
    static final String S3_SECRET_KEY = "storage.s3.aws-secret-access-key";
    static final String GCS_ENDPOINT = "storage.gcs.endpoint";
    static final String AZURE_SAS_TOKEN = "storage.azure.sas-token";
    static final String AZURE_ACCOUNT_KEY = "storage.azure.account-key";
    static final String AZURE_ENDPOINT = "storage.azure.endpoint";

    /** The target parameters masked in displays. */
    private static final Set<String> SECRET_KEYS =
            Set.of(HTTP_PASSWORD, S3_SECRET_KEY, AZURE_SAS_TOKEN, AZURE_ACCOUNT_KEY);

    static final String SOURCE_URL = "url";
    static final String SOURCE_RANGE_READER = "rangeReader";
    static final String SOURCE_USER = "user";
    static final String SOURCE_PASSWORD = "password";

    static final String SAVED_RANGE_READER = "rangeReader";
    static final String SAVED_SETTINGS_ENTRY = "settingsEntry";
    static final String SAVED_CACHING = "useCachingStream";
    static final String UNKNOWN_RANGE_READER = "unknown";

    private static final String TRUE = "true";
    private static final String REGION_QUERY_KEY = "region";

    /**
     * The shortest query value kept as a secret. A shorter value, such as a version number, would mask unrelated text
     * in the messages.
     */
    private static final int SHORTEST_QUERY_SECRET = 8;

    private static final String SAS_SIGNATURE = "sig";

    private static final String KIND_INFERRED = "CogMigration.kindInferred";
    private static final String FROM_ENVIRONMENT = "CogMigration.fromEnvironment";
    private static final String CREDENTIALS_LEFT_OUT = "CogMigration.credentialsLeftOut";
    private static final String NOT_TRANSLATED = "CogMigration.notTranslated";
    private static final String GOOGLE_CREDENTIALS_FILE = "CogMigration.googleCredentialsFile";
    private static final String AZURE_ACCOUNT = "CogMigration.azureAccount";

    /** The community store to translate. */
    private final CommunityCogStore store;

    /** The location of the store, without the prefix of the community module. */
    private final CommunityLocation location;

    /** The ids of the coverages of the store. */
    private final List<String> coverageIds;

    /** The settings of imageio-ext read from the server. */
    private final ImageioEnvironment environment;

    /** The choices of the page. */
    private final MigrationOptions options;

    /** The plan under construction. */
    private final MigrationPlan.Builder plan = MigrationPlan.to(TARGET_TYPE);

    private CogTranslation(
            CommunityCogStore store,
            List<String> coverageIds,
            ImageioEnvironment environment,
            MigrationOptions options) {
        this.store = store;
        this.location = CommunityLocation.of(store.location());
        this.coverageIds = coverageIds;
        this.environment = environment;
        this.options = options;
    }

    static MigrationPlan translate(
            CommunityCogStore store,
            List<String> coverageIds,
            ImageioEnvironment environment,
            MigrationOptions options) {
        return new CogTranslation(store, coverageIds, environment, options).translate();
    }

    private MigrationPlan translate() {
        addSourceDisplay();
        plan.url(targetUrl());
        String provider = store.kind().provider();
        plan.parameter(PROVIDER, provider);
        noteInferredKind();
        blankCoverageNames();
        replaceCommunitySettings();
        translateBackend();
        return plan.build();
    }

    private void addSourceDisplay() {
        plan.source(SOURCE_URL, shownUrl());
        protectQuery();
        if (!store.kindInferred()) {
            String kindName = store.kind().communityName();
            plan.source(SOURCE_RANGE_READER, kindName);
        }
        if (store.hasCredentials()) {
            plan.source(SOURCE_USER, store.user());
            plan.source(SOURCE_PASSWORD, MigrationPlan.MASK);
            plan.secretValue(store.password());
        }
    }

    /**
     * The URL of the store with its query masked: signed URLs keep their tokens in the query. The region query of an
     * {@code s3://} location is no secret, and shows.
     */
    private String shownUrl() {
        if (regionInQuery().isPresent()) {
            return store.url();
        }
        String maskedLocation = location.withQueryMasked();
        return CommunityCogStore.URL_PREFIX + maskedLocation;
    }

    /**
     * Masks the query in the messages, as a whole and value by value, as written and decoded: a message may quote a
     * decoded URL. The query stays in the URL of the plan, because the store needs it to open the file.
     */
    private void protectQuery() {
        String query = location.query();
        if (regionInQuery().isPresent() || query.isEmpty()) {
            return;
        }
        plan.secretValue(query);
        for (String value : location.parameterValues()) {
            String decodedValue = decoded(value);
            protectQueryValue(value);
            protectQueryValue(decodedValue);
        }
    }

    private void protectQueryValue(String value) {
        if (value.length() >= SHORTEST_QUERY_SECRET) {
            plan.secretValue(value);
        }
    }

    /** The value without its percent encoding, or the value itself when its encoding is broken. */
    private static String decoded(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    /**
     * The location of the store. The S3 reader takes the region of an {@code s3://} location from its query, and the
     * COG store takes it as a parameter: the query is dropped.
     */
    private String targetUrl() {
        if (regionInQuery().isEmpty()) {
            return location.text();
        }
        return location.withoutQuery();
    }

    private void noteInferredKind() {
        if (store.kindInferred()) {
            String kindName = store.kind().communityName();
            MigrationNote note = MigrationNote.info(KIND_INFERRED, kindName);
            plan.note(note);
        }
    }

    private void blankCoverageNames() {
        coverageIds.forEach(plan::blankNativeName);
    }

    /** Removes the entry of the community module and keeps its values in the backup, for a revert. */
    private void replaceCommunitySettings() {
        plan.removeMetadata(CommunitySettingsEntry.KEY);
        String rangeReader =
                store.kindInferred() ? UNKNOWN_RANGE_READER : store.kind().communityName();
        plan.saveSetting(SAVED_RANGE_READER, rangeReader);
        String savedEntry = store.entry().savedName();
        plan.saveSetting(SAVED_SETTINGS_ENTRY, savedEntry);
        plan.saveSetting(SAVED_CACHING, String.valueOf(store.useCachingStream()));
    }

    private void translateBackend() {
        switch (store.kind()) {
            case HTTP -> translateHttp();
            case S3 -> translateS3();
            case GS -> translateGoogle();
            case AZURE -> translateAzure();
        }
    }

    private void translateHttp() {
        if (store.hasCredentials()) {
            put(HTTP_USERNAME, store.user());
            put(HTTP_PASSWORD, store.password());
        }
        environment.httpProxyHost().ifPresent(this::noteNotTranslated);
    }

    private void translateS3() {
        String alias = schemeAlias();
        translateS3Region(alias);
        Optional<EnvironmentSetting> endpoint = environment.awsEndpoint(alias);
        endpoint.ifPresent(setting -> copyFromEnvironment(S3_ENDPOINT, setting));
        translateForcePathStyle(alias);
        if (store.hasCredentials()) {
            translateS3StoreCredentials();
        } else {
            translateS3EnvironmentCredentials(alias);
        }
    }

    /** The Google reader takes the user of the store as the URL of a service account file, and ignores the password. */
    private void translateGoogle() {
        if (store.hasCredentials()) {
            MigrationNote note = MigrationNote.difference(GOOGLE_CREDENTIALS_FILE, store.user());
            plan.note(note);
        }
        Optional<EnvironmentSetting> googleHost = environment.googleHost();
        googleHost.ifPresent(setting -> copyFromEnvironment(GCS_ENDPOINT, setting));
    }

    /**
     * The Azure reader takes the user of the store as the account name, and its password as a SAS token or an account
     * key. Without them, it reads the account name and the credentials from the environment.
     */
    private void translateAzure() {
        if (store.hasCredentials()) {
            translateAzureStoreCredentials();
        } else {
            translateAzureEnvironmentCredentials();
            noteAzureAccountName();
        }
        Optional<EnvironmentSetting> serviceUrl = environment.azureServiceUrl();
        serviceUrl.ifPresent(setting -> copyFromEnvironment(AZURE_ENDPOINT, setting));
    }

    /**
     * The S3 reader takes the region of the location before the region of the environment. The region named by the
     * location is written as a parameter because the S3 backend of the COG store does not read it from a path-style
     * host starting with "s3-".
     */
    private void translateS3Region(String alias) {
        Optional<String> locationRegion = regionInQuery().or(location::regionInHost);
        if (locationRegion.isPresent()) {
            put(S3_REGION, locationRegion.get());
            return;
        }
        Optional<EnvironmentSetting> environmentRegion = environment.awsRegion(alias);
        environmentRegion.ifPresent(setting -> copyFromEnvironment(S3_REGION, setting));
    }

    private void translateForcePathStyle(String alias) {
        Optional<EnvironmentSetting> pathStyle = environment.awsForcePathStyle(alias);
        Optional<EnvironmentSetting> forced = pathStyle.filter(setting -> TRUE.equalsIgnoreCase(setting.value()));
        forced.ifPresent(this::forcePathStyle);
    }

    private void forcePathStyle(EnvironmentSetting setting) {
        put(S3_FORCE_PATH_STYLE, TRUE);
        MigrationNote note = MigrationNote.info(FROM_ENVIRONMENT, S3_FORCE_PATH_STYLE, setting.name());
        plan.note(note);
    }

    /** The S3 reader reads anonymously when the user and the password of the store are both empty. */
    private void translateS3StoreCredentials() {
        if (store.user().isEmpty() && store.password().isEmpty()) {
            put(S3_ANONYMOUS, TRUE);
            return;
        }
        put(S3_ACCESS_KEY, store.user());
        put(S3_SECRET_KEY, store.password());
    }

    /** The S3 reader uses the user and password of the environment when both are set. */
    private void translateS3EnvironmentCredentials(String alias) {
        Optional<EnvironmentSetting> user = environment.awsUser(alias);
        Optional<EnvironmentSetting> password = environment.awsPassword(alias);
        if (user.isEmpty() || password.isEmpty()) {
            return;
        }
        Map<String, EnvironmentSetting> credentials = new LinkedHashMap<>();
        credentials.put(S3_ACCESS_KEY, user.get());
        credentials.put(S3_SECRET_KEY, password.get());
        copyCredentials(credentials);
    }

    private void translateAzureStoreCredentials() {
        String credentialKey = isSasToken(store.password()) ? AZURE_SAS_TOKEN : AZURE_ACCOUNT_KEY;
        put(credentialKey, store.password());
        noteOtherAzureAccount();
    }

    /**
     * The COG store takes the account from the host of the URL. Another host, such as an emulator, gives no account to
     * compare with.
     */
    private void noteOtherAzureAccount() {
        Optional<String> urlAccount = location.azureAccount();
        boolean otherAccount = urlAccount
                .filter(account -> !account.equalsIgnoreCase(store.user()))
                .isPresent();
        if (otherAccount) {
            MigrationNote note = MigrationNote.difference(AZURE_ACCOUNT, store.user());
            plan.note(note);
        }
    }

    /** The Azure reader prefers a SAS token of the environment over an account key. */
    private void translateAzureEnvironmentCredentials() {
        Optional<EnvironmentSetting> sasToken = environment.azureSasToken();
        if (sasToken.isPresent()) {
            copyCredentials(Map.of(AZURE_SAS_TOKEN, sasToken.get()));
            return;
        }
        Optional<EnvironmentSetting> accountKey = environment.azureAccountKey();
        accountKey.ifPresent(setting -> copyCredentials(Map.of(AZURE_ACCOUNT_KEY, setting)));
    }

    /** The Azure reader reads the account name of the environment only for a URL without the account in its host. */
    private void noteAzureAccountName() {
        if (location.azureAccount().isEmpty()) {
            environment.azureAccountName().ifPresent(this::noteNotTranslated);
        }
    }

    /** Copies credentials of the environment when the options allow it, and notes them otherwise. */
    private void copyCredentials(Map<String, EnvironmentSetting> credentials) {
        if (options.copyEnvironmentCredentials()) {
            credentials.forEach(this::copyFromEnvironment);
            return;
        }
        List<String> settingNames =
                credentials.values().stream().map(EnvironmentSetting::name).toList();
        String names = String.join(", ", settingNames);
        plan.note(MigrationNote.difference(CREDENTIALS_LEFT_OUT, names));
    }

    private void copyFromEnvironment(String key, EnvironmentSetting setting) {
        put(key, setting.value());
        MigrationNote note = MigrationNote.info(FROM_ENVIRONMENT, key, setting.name());
        plan.note(note);
    }

    private void noteNotTranslated(EnvironmentSetting setting) {
        MigrationNote note = MigrationNote.difference(NOT_TRANSLATED, setting.name());
        plan.note(note);
    }

    /** Adds a target parameter, as a secret when its key names one. */
    private void put(String key, String value) {
        if (SECRET_KEYS.contains(key)) {
            plan.secret(key, value);
        } else {
            plan.parameter(key, value);
        }
    }

    /** The scheme of the location in upper case, as used by imageio-ext to name the S3 settings. */
    private String schemeAlias() {
        String scheme = location.scheme();
        return scheme.toUpperCase(Locale.ROOT);
    }

    /** The region given in the query of an {@code s3://} location of an S3 store, the key in any case. */
    private Optional<String> regionInQuery() {
        boolean s3Location = "s3".equals(location.scheme());
        if (store.kind() != RangeReaderKind.S3 || !s3Location) {
            return Optional.empty();
        }
        return location.parameter(REGION_QUERY_KEY);
    }

    /** Whether a credential has a {@code sig} parameter, as the Azure reader tells a SAS token from an account key. */
    private static boolean isSasToken(String credential) {
        String trimmed = credential.trim();
        String parameters = trimmed.startsWith("?") ? trimmed.substring(1) : trimmed;
        return CommunityLocation.parameterOf(parameters, SAS_SIGNATURE).isPresent();
    }
}
