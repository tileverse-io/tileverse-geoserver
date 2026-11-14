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
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.geoserver.web.storage.migration.EnvironmentSetting;
import io.tileverse.geoserver.web.storage.migration.EnvironmentSetting.Origin;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;

class ImageioEnvironmentTest {

    private static final Origin VARIABLE = Origin.ENVIRONMENT_VARIABLE;
    private static final Origin PROPERTY = Origin.SYSTEM_PROPERTY;

    @ParameterizedTest
    @MethodSource("lookups")
    void followsTheLibraryLookup(
            Function<ImageioEnvironment, Optional<EnvironmentSetting>> setting,
            Map<String, String> variables,
            Map<String, String> properties,
            EnvironmentSetting expected) {
        ImageioEnvironment environment = new ImageioEnvironment(variables::get, properties::get);

        assertThat(setting.apply(environment)).isEqualTo(Optional.ofNullable(expected));
    }

    static Stream<Arguments> lookups() {
        return Stream.of(
                Arguments.of(
                        awsRegion("S3"),
                        Map.of("IIO_S3_AWS_REGION", "a"),
                        Map.of("iio.s3.aws.region", "b"),
                        new EnvironmentSetting("IIO_S3_AWS_REGION", "a", VARIABLE)),
                Arguments.of(
                        awsRegion("S3"),
                        Map.of(),
                        Map.of("iio.s3.aws.region", "b"),
                        new EnvironmentSetting("iio.s3.aws.region", "b", PROPERTY)),
                Arguments.of(
                        Named.of("awsUser(HTTP)", setting(environment -> environment.awsUser("HTTP"))),
                        Map.of("IIO_HTTP_AWS_USER", "AK"),
                        Map.of(),
                        new EnvironmentSetting("IIO_HTTP_AWS_USER", "AK", VARIABLE)),
                Arguments.of(
                        Named.of("awsPassword(S3)", setting(environment -> environment.awsPassword("S3"))),
                        Map.of(),
                        Map.of("iio.s3.aws.password", "SK"),
                        new EnvironmentSetting("iio.s3.aws.password", "SK", PROPERTY)),
                Arguments.of(
                        Named.of("awsEndpoint(S3)", setting(environment -> environment.awsEndpoint("S3"))),
                        Map.of("IIO_S3_AWS_ENDPOINT", "http://e"),
                        Map.of(),
                        new EnvironmentSetting("IIO_S3_AWS_ENDPOINT", "http://e", VARIABLE)),
                Arguments.of(
                        Named.of(
                                "awsForcePathStyle(HTTPS)",
                                setting(environment -> environment.awsForcePathStyle("HTTPS"))),
                        Map.of(),
                        Map.of("iio.https.aws.force.path.style", "true"),
                        new EnvironmentSetting("iio.https.aws.force.path.style", "true", PROPERTY)),
                Arguments.of(
                        httpProxyHost(),
                        Map.of("HTTP_PROXY_HOST", "a"),
                        Map.of("http.proxy.host", "b"),
                        new EnvironmentSetting("HTTP_PROXY_HOST", "a", VARIABLE)),
                Arguments.of(
                        httpProxyHost(),
                        Map.of(),
                        Map.of("http.proxy.host", "b"),
                        new EnvironmentSetting("http.proxy.host", "b", PROPERTY)),
                Arguments.of(
                        googleHost(),
                        Map.of("GS_READER_HOST", "a"),
                        Map.of("gs.reader.host", "b"),
                        new EnvironmentSetting("gs.reader.host", "b", PROPERTY)),
                Arguments.of(
                        googleHost(),
                        Map.of("GS_READER_HOST", "a"),
                        Map.of(),
                        new EnvironmentSetting("GS_READER_HOST", "a", VARIABLE)),
                Arguments.of(
                        azureAccountKey(),
                        Map.of("azure.reader.accountKey", "a"),
                        Map.of("azure.reader.accountkey", "b"),
                        new EnvironmentSetting("azure.reader.accountKey", "a", VARIABLE)),
                Arguments.of(
                        azureAccountKey(),
                        Map.of(),
                        Map.of("azure.reader.accountkey", "b"),
                        new EnvironmentSetting("azure.reader.accountkey", "b", PROPERTY)),
                Arguments.of(azureAccountKey(), Map.of(), Map.of("azure.reader.accountKey", "b"), null),
                Arguments.of(
                        azureSasToken(),
                        Map.of("AZURE_READER_SASTOKEN", "a"),
                        Map.of("azure.reader.sasToken", "b"),
                        new EnvironmentSetting("azure.reader.sasToken", "b", PROPERTY)),
                Arguments.of(
                        azureSasToken(),
                        Map.of("AZURE_READER_SASTOKEN", "a"),
                        Map.of(),
                        new EnvironmentSetting("AZURE_READER_SASTOKEN", "a", VARIABLE)),
                Arguments.of(
                        azureServiceUrl(),
                        Map.of("azure.reader.serviceurl", "a"),
                        Map.of("azure.reader.serviceurl", "b"),
                        new EnvironmentSetting("azure.reader.serviceurl", "a", VARIABLE)),
                Arguments.of(
                        azureServiceUrl(),
                        Map.of(),
                        Map.of("azure.reader.serviceurl", "b"),
                        new EnvironmentSetting("azure.reader.serviceurl", "b", PROPERTY)),
                Arguments.of(
                        azureAccountName(),
                        Map.of("azure.reader.accountName", "a"),
                        Map.of(),
                        new EnvironmentSetting("azure.reader.accountName", "a", VARIABLE)),
                Arguments.of(
                        azureAccountName(),
                        Map.of(),
                        Map.of("azure.reader.accountname", "b"),
                        new EnvironmentSetting("azure.reader.accountname", "b", PROPERTY)));
    }

    @Test
    void shownMasksSecrets() {
        Map<String, String> variables = Map.of(
                "IIO_S3_AWS_USER", "AK",
                "IIO_S3_AWS_PASSWORD", "SK",
                "azure.reader.accountKey", "KEY");
        Map<String, String> properties = Map.of("iio.https.aws.region", "eu-west-1");
        ImageioEnvironment environment = new ImageioEnvironment(variables::get, properties::get);

        List<EnvironmentSetting> shown = environment.shown();

        assertThat(shown)
                .containsExactlyInAnyOrder(
                        new EnvironmentSetting("IIO_S3_AWS_USER", "AK", VARIABLE),
                        new EnvironmentSetting("IIO_S3_AWS_PASSWORD", MigrationPlan.MASK, VARIABLE),
                        new EnvironmentSetting("iio.https.aws.region", "eu-west-1", PROPERTY),
                        new EnvironmentSetting("azure.reader.accountKey", MigrationPlan.MASK, VARIABLE));
    }

    @Test
    void shownIsEmptyWhenNothingIsSet() {
        ImageioEnvironment environment = new ImageioEnvironment(name -> null, name -> null);

        assertThat(environment.shown()).isEmpty();
    }

    private static Named<Function<ImageioEnvironment, Optional<EnvironmentSetting>>> awsRegion(String alias) {
        return Named.of("awsRegion(" + alias + ")", setting(environment -> environment.awsRegion(alias)));
    }

    private static Named<Function<ImageioEnvironment, Optional<EnvironmentSetting>>> httpProxyHost() {
        return Named.of("httpProxyHost", setting(ImageioEnvironment::httpProxyHost));
    }

    private static Named<Function<ImageioEnvironment, Optional<EnvironmentSetting>>> googleHost() {
        return Named.of("googleHost", setting(ImageioEnvironment::googleHost));
    }

    private static Named<Function<ImageioEnvironment, Optional<EnvironmentSetting>>> azureAccountKey() {
        return Named.of("azureAccountKey", setting(ImageioEnvironment::azureAccountKey));
    }

    private static Named<Function<ImageioEnvironment, Optional<EnvironmentSetting>>> azureSasToken() {
        return Named.of("azureSasToken", setting(ImageioEnvironment::azureSasToken));
    }

    private static Named<Function<ImageioEnvironment, Optional<EnvironmentSetting>>> azureServiceUrl() {
        return Named.of("azureServiceUrl", setting(ImageioEnvironment::azureServiceUrl));
    }

    private static Named<Function<ImageioEnvironment, Optional<EnvironmentSetting>>> azureAccountName() {
        return Named.of("azureAccountName", setting(ImageioEnvironment::azureAccountName));
    }

    private static Function<ImageioEnvironment, Optional<EnvironmentSetting>> setting(
            Function<ImageioEnvironment, Optional<EnvironmentSetting>> accessor) {
        return accessor;
    }
}
