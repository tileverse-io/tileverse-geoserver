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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.geoserver.cog.migration.CommunitySettingsEntry.State;
import io.tileverse.geoserver.web.storage.migration.MigrationNote;
import io.tileverse.geoserver.web.storage.migration.MigrationOptions;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;

class CogTranslationTest {

    private static final String S3_URL = "cog://s3://b/a.tif";
    private static final String AZURE_URL = "cog://https://acc.blob.core.windows.net/c/a.tif";
    private static final Map<String, String> NOTHING = Map.of();
    private static final MigrationOptions LEAVE_CREDENTIALS_OUT = new MigrationOptions(false);

    @ParameterizedTest
    @MethodSource("stores")
    void translatesStores(
            CommunityCogStore store, ImageioEnvironment environment, String url, Map<String, String> expected) {
        MigrationPlan plan = translate(store, environment);

        assertThat(plan.targetType()).isEqualTo("COG");
        assertThat(plan.targetUrl()).contains(url);
        assertThat(plan.targetParameters()).isEqualTo(expected);
        assertThat(plan.isBlocked()).isFalse();
    }

    static Stream<Arguments> stores() {
        return Stream.of(
                Arguments.of(
                        store(RangeReaderKind.HTTP, "cog://https://h/a.tif"),
                        environment(NOTHING, NOTHING),
                        "https://h/a.tif",
                        Map.of("storage.provider", "http")),
                Arguments.of(
                        withCredentials(store(RangeReaderKind.HTTP, "cog://https://h/a.tif"), "u", "p"),
                        environment(NOTHING, NOTHING),
                        "https://h/a.tif",
                        Map.of(
                                "storage.provider", "http",
                                "storage.http.username", "u",
                                "storage.http.password", "p")),
                Arguments.of(
                        store(RangeReaderKind.S3, S3_URL),
                        environment(
                                Map.of(
                                        "IIO_S3_AWS_REGION", "us-east-1",
                                        "IIO_S3_AWS_ENDPOINT", "http://s3proxy:80",
                                        "IIO_S3_AWS_FORCE_PATH_STYLE", "true"),
                                NOTHING),
                        "s3://b/a.tif",
                        Map.of(
                                "storage.provider", "s3",
                                "storage.s3.region", "us-east-1",
                                "storage.s3.endpoint", "http://s3proxy:80",
                                "storage.s3.force-path-style", "true")),
                Arguments.of(
                        store(RangeReaderKind.S3, "cog://s3://b/a.tif?REGION=eu-west-1"),
                        environment(Map.of("IIO_S3_AWS_REGION", "us-east-1"), NOTHING),
                        "s3://b/a.tif",
                        Map.of("storage.provider", "s3", "storage.s3.region", "eu-west-1")),
                Arguments.of(
                        store(RangeReaderKind.S3, "cog://https://b.s3.amazonaws.com/a.tif"),
                        environment(NOTHING, Map.of("iio.https.aws.region", "eu-west-1")),
                        "https://b.s3.amazonaws.com/a.tif",
                        Map.of("storage.provider", "s3", "storage.s3.region", "eu-west-1")),
                Arguments.of(
                        store(RangeReaderKind.S3, "cog://https://b.s3.eu-west-1.amazonaws.com/a.tif"),
                        environment(Map.of("IIO_HTTPS_AWS_REGION", "us-east-1"), NOTHING),
                        "https://b.s3.eu-west-1.amazonaws.com/a.tif",
                        Map.of("storage.provider", "s3", "storage.s3.region", "eu-west-1")),
                Arguments.of(
                        withCredentials(store(RangeReaderKind.S3, S3_URL), "AK", "SK"),
                        environment(Map.of("IIO_S3_AWS_USER", "EK", "IIO_S3_AWS_PASSWORD", "ES"), NOTHING),
                        "s3://b/a.tif",
                        Map.of(
                                "storage.provider", "s3",
                                "storage.s3.aws-access-key-id", "AK",
                                "storage.s3.aws-secret-access-key", "SK")),
                Arguments.of(
                        withCredentials(store(RangeReaderKind.S3, S3_URL), "", ""),
                        environment(NOTHING, NOTHING),
                        "s3://b/a.tif",
                        Map.of("storage.provider", "s3", "storage.s3.anonymous", "true")),
                Arguments.of(
                        store(RangeReaderKind.S3, S3_URL),
                        environment(Map.of("IIO_S3_AWS_USER", "AK", "IIO_S3_AWS_PASSWORD", "SK"), NOTHING),
                        "s3://b/a.tif",
                        Map.of(
                                "storage.provider", "s3",
                                "storage.s3.aws-access-key-id", "AK",
                                "storage.s3.aws-secret-access-key", "SK")),
                Arguments.of(
                        store(RangeReaderKind.GS, "cog://gs://b/a.tif"),
                        environment(NOTHING, Map.of("gs.reader.host", "http://fake:4443")),
                        "gs://b/a.tif",
                        Map.of("storage.provider", "gcs", "storage.gcs.endpoint", "http://fake:4443")),
                Arguments.of(
                        withCredentials(store(RangeReaderKind.AZURE, AZURE_URL), "acc", "sv=1&sig=abc"),
                        environment(NOTHING, NOTHING),
                        "https://acc.blob.core.windows.net/c/a.tif",
                        Map.of("storage.provider", "azure", "storage.azure.sas-token", "sv=1&sig=abc")),
                Arguments.of(
                        withCredentials(store(RangeReaderKind.AZURE, AZURE_URL), "acc", "KEY"),
                        environment(NOTHING, NOTHING),
                        "https://acc.blob.core.windows.net/c/a.tif",
                        Map.of("storage.provider", "azure", "storage.azure.account-key", "KEY")),
                Arguments.of(
                        store(RangeReaderKind.AZURE, AZURE_URL),
                        environment(
                                Map.of(
                                        "azure.reader.accountKey", "KEY",
                                        "AZURE_READER_SASTOKEN", "sv=1&sig=abc"),
                                NOTHING),
                        "https://acc.blob.core.windows.net/c/a.tif",
                        Map.of("storage.provider", "azure", "storage.azure.sas-token", "sv=1&sig=abc")));
    }

    @Test
    void leftOutCredentialsAreNoted() {
        ImageioEnvironment environment =
                environment(Map.of("IIO_S3_AWS_USER", "AK", "IIO_S3_AWS_PASSWORD", "SK"), NOTHING);

        MigrationPlan plan = CogTranslation.translate(
                store(RangeReaderKind.S3, S3_URL), List.of(), environment, LEAVE_CREDENTIALS_OUT);

        assertThat(plan.targetParameters()).containsOnlyKeys("storage.provider");
        assertThat(plan.notes())
                .containsExactly(MigrationNote.difference(
                        "CogMigration.credentialsLeftOut", "IIO_S3_AWS_USER, IIO_S3_AWS_PASSWORD"));
    }

    @Test
    void azureLeftOutTokenIsNoted() {
        ImageioEnvironment environment = environment(Map.of("AZURE_READER_SASTOKEN", "sv=1&sig=abc"), NOTHING);

        MigrationPlan plan = CogTranslation.translate(
                store(RangeReaderKind.AZURE, AZURE_URL), List.of(), environment, LEAVE_CREDENTIALS_OUT);

        assertThat(plan.targetParameters()).containsOnlyKeys("storage.provider");
        assertThat(plan.notes())
                .containsExactly(MigrationNote.difference("CogMigration.credentialsLeftOut", "AZURE_READER_SASTOKEN"));
    }

    @Test
    void environmentValuesAreNoted() {
        Map<String, String> variables = Map.of(
                "IIO_S3_AWS_REGION", "us-east-1",
                "IIO_S3_AWS_ENDPOINT", "http://s3proxy:80",
                "IIO_S3_AWS_FORCE_PATH_STYLE", "TRUE",
                "IIO_S3_AWS_USER", "AK");
        Map<String, String> properties = Map.of("iio.s3.aws.password", "SK");

        MigrationPlan plan = translate(store(RangeReaderKind.S3, S3_URL), environment(variables, properties));

        assertThat(plan.notes())
                .containsExactlyInAnyOrder(
                        fromEnvironment("storage.s3.region", "IIO_S3_AWS_REGION"),
                        fromEnvironment("storage.s3.endpoint", "IIO_S3_AWS_ENDPOINT"),
                        fromEnvironment("storage.s3.force-path-style", "IIO_S3_AWS_FORCE_PATH_STYLE"),
                        fromEnvironment("storage.s3.aws-access-key-id", "IIO_S3_AWS_USER"),
                        fromEnvironment("storage.s3.aws-secret-access-key", "iio.s3.aws.password"));
        assertThat(plan.notes()).allSatisfy(note -> assertThat(note.arguments()).doesNotContain("SK"));
    }

    @Test
    void secretsAreMasked() {
        CommunityCogStore store = withCredentials(store(RangeReaderKind.S3, S3_URL), "AK", "SK");

        MigrationPlan plan = translate(store, environment(NOTHING, NOTHING));

        assertThat(plan.targetDisplay()).containsEntry("storage.s3.aws-secret-access-key", MigrationPlan.MASK);
        assertThat(plan.sourceDisplay())
                .containsEntry("url", S3_URL)
                .containsEntry("rangeReader", "S3")
                .containsEntry("user", "AK")
                .containsEntry("password", MigrationPlan.MASK);
        assertThat(plan.scrub("x SK y")).isEqualTo("x ******** y");
    }

    // A signed URL keeps its token in the query: the store needs it, the page and the messages do not show it
    @Test
    void signedQueryIsMasked() {
        String query = "sv=2020&sig=Abc%2Fdef123";
        String location = "https://h/a.tif?" + query;
        CommunityCogStore store = store(RangeReaderKind.HTTP, "cog://" + location);

        MigrationPlan plan = translate(store, environment(NOTHING, NOTHING));

        assertThat(plan.targetUrl()).contains(location);
        assertThat(plan.sourceDisplay()).containsEntry("url", "cog://https://h/a.tif?********");
        assertThat(plan.targetDisplay().values()).noneMatch(value -> value.contains("Abc%2Fdef123"));
        assertThat(plan.scrub("cannot open " + location)).isEqualTo("cannot open https://h/a.tif?********");
        assertThat(plan.scrub("sig Abc/def123 expired")).isEqualTo("sig ******** expired");
        assertThat(plan.secretValues()).containsExactlyInAnyOrder(query, "Abc%2Fdef123", "Abc/def123");
    }

    @Test
    void regionQueryIsNoSecret() {
        String url = "cog://s3://b/a.tif?region=eu-west-1";

        MigrationPlan plan = translate(store(RangeReaderKind.S3, url), environment(NOTHING, NOTHING));

        assertThat(plan.sourceDisplay()).containsEntry("url", url);
        assertThat(plan.secretValues()).isEmpty();
    }

    @Test
    void environmentSecretsAreScrubbed() {
        ImageioEnvironment environment = environment(Map.of("azure.reader.accountKey", "KEY"), NOTHING);

        MigrationPlan plan = translate(store(RangeReaderKind.AZURE, AZURE_URL), environment);

        assertThat(plan.targetDisplay()).containsEntry("storage.azure.account-key", MigrationPlan.MASK);
        assertThat(plan.scrub("x KEY y")).isEqualTo("x ******** y");
    }

    @Test
    void inferredKindIsNoted() {
        CommunityCogStore store =
                new CommunityCogStore(S3_URL, State.LOST, RangeReaderKind.S3, true, false, null, null);

        MigrationPlan plan = translate(store, environment(NOTHING, NOTHING));

        assertThat(plan.targetParameters()).containsEntry("storage.provider", "s3");
        assertThat(plan.notes()).containsExactly(MigrationNote.info("CogMigration.kindInferred", "S3"));
        assertThat(plan.savedSettings()).containsEntry("rangeReader", "unknown").containsEntry("settingsEntry", "lost");
        assertThat(plan.sourceDisplay()).containsOnlyKeys("url");
    }

    @Test
    void savesTheCommunitySettings() {
        MigrationPlan plan = translate(store(RangeReaderKind.S3, S3_URL), environment(NOTHING, NOTHING));

        assertThat(plan.savedSettings())
                .isEqualTo(Map.of("rangeReader", "S3", "settingsEntry", "present", "useCachingStream", "false"));
        assertThat(plan.removedMetadataKeys()).containsExactly("CogSettings.Key");
    }

    @Test
    void blanksTheCoverageNames() {
        MigrationPlan plan = CogTranslation.translate(
                store(RangeReaderKind.HTTP, "cog://https://h/a.tif"),
                List.of("c1", "c2"),
                environment(NOTHING, NOTHING),
                MigrationOptions.DEFAULTS);

        assertThat(plan.nativeNames()).isEqualTo(Map.of("c1", Optional.empty(), "c2", Optional.empty()));
    }

    @Test
    void proxyIsNotTranslated() {
        ImageioEnvironment environment = environment(Map.of("HTTP_PROXY_HOST", "proxy"), NOTHING);

        MigrationPlan plan = translate(store(RangeReaderKind.HTTP, "cog://https://h/a.tif"), environment);

        assertThat(plan.targetParameters()).containsOnlyKeys("storage.provider");
        assertThat(plan.notes())
                .containsExactly(MigrationNote.difference("CogMigration.notTranslated", "HTTP_PROXY_HOST"));
    }

    @Test
    void googleFileIsADifference() {
        CommunityCogStore store =
                withCredentials(store(RangeReaderKind.GS, "cog://gs://b/a.tif"), "file:/keys/sa.json", "");

        MigrationPlan plan = translate(store, environment(NOTHING, NOTHING));

        assertThat(plan.targetParameters()).containsOnlyKeys("storage.provider");
        assertThat(plan.notes())
                .containsExactly(MigrationNote.difference("CogMigration.googleCredentialsFile", "file:/keys/sa.json"));
    }

    @ParameterizedTest
    @MethodSource("regionLocations")
    void regionComesFromTheLocation(String url, Map<String, String> expected, List<MigrationNote> notes) {
        Map<String, String> variables = Map.of("IIO_S3_AWS_REGION", "us-east-1", "IIO_HTTPS_AWS_REGION", "us-east-1");

        MigrationPlan plan = translate(store(RangeReaderKind.S3, url), environment(variables, NOTHING));

        assertThat(plan.targetParameters()).isEqualTo(expected);
        assertThat(plan.notes()).isEqualTo(notes);
    }

    static Stream<Arguments> regionLocations() {
        Map<String, String> hostRegion = Map.of("storage.provider", "s3", "storage.s3.region", "eu-west-1");
        Map<String, String> environmentRegion = Map.of("storage.provider", "s3", "storage.s3.region", "us-east-1");
        return Stream.of(
                Arguments.of("cog://https://b.s3.eu-west-1.amazonaws.com/a.tif", hostRegion, List.of()),
                Arguments.of("cog://https://b.s3-eu-west-1.amazonaws.com/a.tif", hostRegion, List.of()),
                Arguments.of("cog://https://s3.eu-west-1.amazonaws.com/b/a.tif", hostRegion, List.of()),
                Arguments.of("cog://https://s3-eu-west-1.amazonaws.com/b/a.tif", hostRegion, List.of()),
                Arguments.of(
                        "cog://https://b.s3.amazonaws.com/a.tif",
                        environmentRegion,
                        List.of(fromEnvironment("storage.s3.region", "IIO_HTTPS_AWS_REGION"))),
                Arguments.of(
                        "cog://https://s3.amazonaws.com/b/a.tif",
                        environmentRegion,
                        List.of(fromEnvironment("storage.s3.region", "IIO_HTTPS_AWS_REGION"))),
                Arguments.of(
                        S3_URL, environmentRegion, List.of(fromEnvironment("storage.s3.region", "IIO_S3_AWS_REGION"))),
                Arguments.of(
                        "cog://s3://b/a.tif?region=eu-west-1",
                        Map.of("storage.provider", "s3", "storage.s3.region", "eu-west-1"),
                        List.of()));
    }

    @ParameterizedTest
    @MethodSource("azureAccounts")
    void azureAccountIsComparedToHost(String url, String user, List<MigrationNote> notes) {
        CommunityCogStore store = withCredentials(store(RangeReaderKind.AZURE, url), user, "KEY");

        MigrationPlan plan = translate(store, environment(NOTHING, NOTHING));

        assertThat(plan.notes()).isEqualTo(notes);
    }

    static Stream<Arguments> azureAccounts() {
        return Stream.of(
                Arguments.of(
                        AZURE_URL, "other", List.of(MigrationNote.difference("CogMigration.azureAccount", "other"))),
                Arguments.of(AZURE_URL, "ACC", List.of()),
                Arguments.of("cog://http://azurite:10000/devstoreaccount1/c/a.tif", "devstoreaccount1", List.of()),
                Arguments.of("cog://http://azurite:10000/devstoreaccount1/c/a.tif", "other", List.of()),
                Arguments.of("cog://https://acc.blob.core.windows.net.example.com/c/a.tif", "other", List.of()));
    }

    @Test
    void azureEmulatorSettingsAreRead() {
        Map<String, String> variables = Map.of(
                "azure.reader.serviceurl", "http://azurite:10000/acc",
                "azure.reader.accountName", "acc");
        CommunityCogStore store = store(RangeReaderKind.AZURE, "cog://http://azurite:10000/acc/c/a.tif");

        MigrationPlan plan = translate(store, environment(variables, NOTHING));

        assertThat(plan.targetParameters()).containsEntry("storage.azure.endpoint", "http://azurite:10000/acc");
        assertThat(plan.notes())
                .containsExactlyInAnyOrder(
                        fromEnvironment("storage.azure.endpoint", "azure.reader.serviceurl"),
                        MigrationNote.difference("CogMigration.notTranslated", "azure.reader.accountName"));
    }

    @Test
    void cachingFamilyIsIgnored() {
        Map<String, String> variables = Map.of("IIO_COG_CACHING_USEDISK", "true", "IIO_S3_AWS_MAX_POOL_SIZE", "9");
        ImageioEnvironment environment = environment(variables, NOTHING);

        MigrationPlan plan = translate(store(RangeReaderKind.S3, S3_URL), environment);

        assertThat(plan.targetParameters()).containsOnlyKeys("storage.provider");
        assertThat(plan.notes()).isEmpty();
        assertThat(environment.shown()).isEmpty();
    }

    private static MigrationPlan translate(CommunityCogStore store, ImageioEnvironment environment) {
        return CogTranslation.translate(store, List.of(), environment, MigrationOptions.DEFAULTS);
    }

    private static MigrationNote fromEnvironment(String key, String settingName) {
        return MigrationNote.info("CogMigration.fromEnvironment", key, settingName);
    }

    /** A store with the settings entry of the community page. */
    private static CommunityCogStore store(RangeReaderKind kind, String url) {
        return new CommunityCogStore(url, State.PRESENT, kind, false, false, null, null);
    }

    private static CommunityCogStore withCredentials(CommunityCogStore store, String user, String password) {
        return new CommunityCogStore(
                store.url(),
                store.entry(),
                store.kind(),
                store.kindInferred(),
                store.useCachingStream(),
                user,
                password);
    }

    private static ImageioEnvironment environment(Map<String, String> variables, Map<String, String> properties) {
        return new ImageioEnvironment(variables::get, properties::get);
    }
}
