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
package io.tileverse.geoserver.cog.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;

import org.apache.wicket.Page;
import org.apache.wicket.markup.html.form.Form;
import org.apache.wicket.markup.html.form.FormComponent;
import org.apache.wicket.model.IModel;
import org.apache.wicket.model.Model;
import org.apache.wicket.resource.loader.IStringResourceLoader;
import org.apache.wicket.settings.ResourceSettings;
import org.apache.wicket.util.string.Strings;
import org.apache.wicket.util.tester.FormTester;
import org.apache.wicket.util.tester.TagTester;
import org.apache.wicket.util.tester.WicketTester;
import org.apache.wicket.validation.validator.RangeValidator;
import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.impl.CoverageStoreInfoImpl;
import org.geoserver.web.GeoServerResourceStreamLocator;
import org.geoserver.web.GeoServerStringResourceLoader;
import org.geoserver.web.data.store.panel.ParamPanel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.geoserver.web.storage.StorageParamsPanel;
import io.tileverse.geoserver.web.storage.browser.PickMode;
import io.tileverse.geoserver.web.storage.browser.StorageLocationField;

import de.agilecoders.wicket.webjars.WicketWebjars;

/**
 * Pins what the COG store edit panel adds to its base class, without a running GeoServer: the {@code (String, Form)}
 * constructor resolved reflectively by {@code StoreExtensionPoints}, the required URL field, and the byte-range cache
 * ticked by default. The shared parameter rendering is tested by {@code StorageAwareCoverageStoreEditPanelTest} in
 * storage-web.
 *
 * <p>Also pins the listing limit field: below the URL field, optional, a number input for a whole number above zero,
 * saved as text among the connection parameters of the store and removed from them when emptied. An environment
 * placeholder stays among them. The sample text of the empty field tells the limit in force.
 *
 * <p>Also pins the browsing of the URL field: it picks a COG file or a folder, shows the COG columns, and writes a
 * local choice as an absolute path.
 */
class CogCoverageStoreEditPanelTest {

    private static final String FORM_PATH = "form";

    private static final String LIMIT_PANEL_PATH = "panel:listingLimitPanel";

    private static final String LIMIT_FIELD_PATH = LIMIT_PANEL_PATH + ":border:border_body:paramValue";

    private static final String DEPLOYMENT_LIMIT_PROPERTY = "io.tileverse.cog.listing.limit";

    private WicketTester tester;

    @BeforeEach
    void startTester() {
        // A Form needs a <form> tag and the panel inside it a nested tag; the default page markup is a single <span>.
        tester = new WicketTester() {
            @Override
            protected String createPageMarkup(String componentId) {
                return "<html><head></head><body><form wicket:id='" + componentId
                        + "'><span wicket:id='panel'></span></form></body></html>";
            }
        };
        // The storage section's region dropdown needs webjars installed before the first render.
        WicketWebjars.install(tester.getApplication());
        // The panel's markup uses GeoServer core resource keys missing from a bare WicketTester.
        tester.getApplication().getResourceSettings().setThrowExceptionOnMissingResource(false);
    }

    @AfterEach
    void stopTester() {
        tester.destroy();
    }

    @AfterEach
    void clearTheLimitOfTheDeployment() {
        System.clearProperty(DEPLOYMENT_LIMIT_PROPERTY);
    }

    @Test
    void exposesThePublicReflectiveConstructor() throws NoSuchMethodException {
        Constructor<CogCoverageStoreEditPanel> constructor =
                CogCoverageStoreEditPanel.class.getConstructor(String.class, Form.class);

        assertThat(constructor).isNotNull();
    }

    @Test
    void rendersARequiredUrlField() {
        CogCoverageStoreEditPanel panel = renderPanel(newStore());

        ParamPanel<?> urlPanel = (ParamPanel<?>) panel.get("urlPanel");

        assertThat(urlPanel.getFormComponent().isRequired()).isTrue();
    }

    @Test
    void theUrlFieldBrowses() {
        CogCoverageStoreEditPanel panel = renderPanel(newStore());

        assertThat(panel.get("urlPanel")).isInstanceOf(StorageLocationField.class);
    }

    @Test
    void browsingWritesLocalPaths() {
        CogCoverageStoreEditPanel panel = renderPanel(newStore());

        assertThat(panel.browsing()).hasValueSatisfying(browsing -> {
            assertThat(browsing.pickMode()).isEqualTo(PickMode.FILE_OR_FOLDER);
            assertThat(browsing.columns()).isInstanceOf(CogFileColumns.class);
            assertThat(browsing.localPaths()).isTrue();
        });
    }

    // GeoServer looks up "<panel>.url" before "url": the placeholder must not sit under the key of the label
    @Test
    void theUrlLabelIsNotThePlaceholder() {
        lookUpLabelsAsGeoServerDoes();
        CogCoverageStoreEditPanel panel = renderPanel(newStore());
        ParamPanel<?> urlPanel = (ParamPanel<?>) panel.get("urlPanel");
        IModel<String> label = urlPanel.getFormComponent().getLabel();

        assertThat(label.getObject()).isEqualTo("URL");
    }

    // the byte-range cache is on by default for a COG store, and a store may turn it off
    @Test
    void cachingIsTickedByDefault() {
        CoverageStoreInfo store = newStore();
        store.getConnectionParameters().put("storage.provider", "s3");
        CogCoverageStoreEditPanel panel = renderPanel(store);

        StorageParamsPanel storage = (StorageParamsPanel) panel.get("storageParams");
        ParamPanel<?> caching = (ParamPanel<?>) storage.fieldFor("storage.caching.enabled");

        assertThat(caching.getFormComponent().getModelObject()).isEqualTo(Boolean.TRUE);
    }

    @Test
    void theUrlPlaceholderHintsAtTheObjectDirectoryAndGlobForms() throws IOException {
        Properties labels = labels();

        assertThat(labels.getProperty("CogCoverageStoreEditPanel.urlExamples"))
                .isEqualTo("/path/to/file.tif, s3://bucket/prefix/, s3://bucket/prefix/**/*.tif");
    }

    @Test
    void theUrlHintsShowAGlobUnderAPrefixAndAdviseANarrowOne() throws IOException {
        Properties labels = labels();
        String placeholder = labels.getProperty("CogCoverageStoreEditPanel.urlExamples");
        String tooltip = labels.getProperty("CogCoverageStoreEditPanel.urlExamples.tooltip");

        assertThat(placeholder).as("no glob over a whole bucket").doesNotContain("bucket/**");
        assertThat(tooltip)
                .as("no glob over a whole bucket")
                .doesNotContain("bucket/**")
                .contains("s3://bucket/prefix/**/*.tif")
                .contains("Keep a glob narrow")
                .contains("listing limit");
    }

    @Test
    void theUrlFieldRendersItsDescriptionAsATooltip() throws IOException {
        lookUpLabelsAsGeoServerDoes();
        renderPanel(newStore());

        TagTester urlPanel = tester.getTagByWicketId("urlPanel");
        String renderedTitle = urlPanel.getAttribute("title");
        CharSequence tooltip = Strings.unescapeMarkup(renderedTitle);
        Properties labels = labels();
        String description = labels.getProperty("CogCoverageStoreEditPanel.urlExamples.tooltip");

        assertThat(tooltip).isNotEmpty().hasToString(description);
    }

    @Test
    void theUrlInputShowsTheExamples() throws IOException {
        lookUpLabelsAsGeoServerDoes();
        renderPanel(newStore());

        TagTester urlPanel = tester.getTagByWicketId("urlPanel");
        TagTester urlInput = urlPanel.getChild("wicket:id", "paramValue");
        CharSequence placeholder = Strings.unescapeMarkup(urlInput.getAttribute("placeholder"));
        Properties labels = labels();
        String examples = labels.getProperty("CogCoverageStoreEditPanel.urlExamples");

        assertThat(placeholder).isNotEmpty().hasToString(examples);
    }

    @Test
    void theUrlAndTheListingLimitTooltipsNameTheDirectoryAndTheGlobAlike() throws IOException {
        Properties labels = labels();

        assertThat(labels.getProperty("CogCoverageStoreEditPanel.urlExamples.tooltip"))
                .contains("directory")
                .contains("glob");
        assertThat(labels.getProperty("CogCoverageStoreEditPanel.listingLimit.tooltip"))
                .contains("directory or glob URL");
    }

    @Test
    void rendersAnOptionalWholeNumberFieldForTheListingLimit() {
        CogCoverageStoreEditPanel panel = renderPanel(newStore());

        ParamPanel<?> limitPanel = (ParamPanel<?>) panel.get("listingLimitPanel");
        FormComponent<?> limitField = limitPanel.getFormComponent();

        assertThat(limitField.isRequired()).isFalse();
        assertThat(limitField.getType()).isEqualTo(Integer.class);
        assertThat(limitField.getValidators()).hasAtLeastOneElementOfType(RangeValidator.class);
    }

    @Test
    void theListingLimitFieldRendersBetweenTheUrlAndTheStorageParameters() {
        renderPanel(newStore());

        int urlField = renderedPositionOf("urlPanel");
        int limitField = renderedPositionOf("listingLimitPanel");
        int storageSection = renderedPositionOf("storageParams");
        assertThat(urlField).as("the URL field renders").isNotNegative();
        assertThat(limitField).as("the listing limit follows the URL field").isGreaterThan(urlField);
        assertThat(storageSection)
                .as("the storage section follows the listing limit")
                .isGreaterThan(limitField);
    }

    @Test
    void theListingLimitFieldIsANumberInputFromOneUp() {
        renderPanel(newStore());

        TagTester limitInput = renderedLimitInput();

        assertThat(limitInput.getName()).isEqualTo("input");
        assertThat(limitInput.getAttribute("type")).isEqualTo("number");
        assertThat(limitInput.getAttribute("min")).isEqualTo("1");
    }

    @Test
    void theSampleTextOfAnEmptyListingLimitFieldIsTheLimitOfTheDeployment() {
        System.setProperty(DEPLOYMENT_LIMIT_PROPERTY, "300");

        renderPanel(newStore());

        TagTester limitInput = renderedLimitInput();
        assertThat(limitInput.getAttribute("value")).isEmpty();
        assertThat(limitInput.getAttribute("placeholder")).isEqualTo("300");
    }

    @Test
    void theSampleTextOfAStoreHoldingAnEnvironmentPlaceholderIsThePlaceholder() {
        System.setProperty(DEPLOYMENT_LIMIT_PROPERTY, "300");
        CoverageStoreInfo store = newStore();
        store.getConnectionParameters().put("cog.listing.limit", "${COG_LIMIT}");

        renderPanel(store);

        TagTester limitInput = renderedLimitInput();
        assertThat(limitInput.getAttribute("value")).isEmpty();
        assertThat(limitInput.getAttribute("placeholder")).isEqualTo("${COG_LIMIT}");
    }

    @Test
    void theListingLimitFieldShowsTheParameterOfTheStore() {
        CoverageStoreInfo store = newStore();
        store.getConnectionParameters().put("cog.listing.limit", "20000");

        CogCoverageStoreEditPanel panel = renderPanel(store);

        ParamPanel<?> limitPanel = (ParamPanel<?>) panel.get("listingLimitPanel");
        FormComponent<?> limitField = limitPanel.getFormComponent();
        assertThat(limitField.getModelObject()).isEqualTo(20_000);
        TagTester limitInput = renderedLimitInput();
        assertThat(limitInput.getAttribute("value")).isEqualTo("20000");
    }

    @Test
    void theListingLimitHasALabelAndAWarningAboutSlowEndpoints() throws IOException {
        Properties labels = labels();

        assertThat(labels.getProperty("CogCoverageStoreEditPanel.listingLimit")).isEqualTo("Listing limit");
        assertThat(labels.getProperty("CogCoverageStoreEditPanel.listingLimit.tooltip"))
                .contains("shown in the empty field")
                .contains("slow or distant endpoint");
    }

    @Test
    void theListingLimitFieldRendersItsLabelAndItsWarningAsATooltip() throws IOException {
        lookUpLabelsAsGeoServerDoes();
        renderPanel(newStore());

        TagTester limitPanel = tester.getTagByWicketId("listingLimitPanel");
        TagTester label = limitPanel.getChild("wicket:id", "paramName");
        String renderedTitle = limitPanel.getAttribute("title");
        CharSequence tooltip = Strings.unescapeMarkup(renderedTitle);
        Properties labels = labels();
        String warning = labels.getProperty("CogCoverageStoreEditPanel.listingLimit.tooltip");

        assertThat(label.getValue()).isEqualTo("Listing limit");
        assertThat(tooltip).isNotEmpty().hasToString(warning);
    }

    @Test
    void theListingLimitShowsItsLabelAndItsTooltipInTheLanguageOfTheSession() throws IOException {
        lookUpLabelsAsGeoServerDoes();
        tester.getSession().setLocale(Locale.GERMAN);
        renderPanel(newStore());

        TagTester limitPanel = tester.getTagByWicketId("listingLimitPanel");
        TagTester label = limitPanel.getChild("wicket:id", "paramName");
        CharSequence tooltip = Strings.unescapeMarkup(limitPanel.getAttribute("title"));
        Properties german = labels("GeoServerApplication_de.properties");

        assertThat(label.getValue())
                .isEqualTo(german.getProperty("CogCoverageStoreEditPanel.listingLimit"))
                .isNotEqualTo("Listing limit");
        assertThat(tooltip)
                .isNotEmpty()
                .hasToString(german.getProperty("CogCoverageStoreEditPanel.listingLimit.tooltip"));
    }

    @Test
    void savingANumberStoresTheListingLimitAsText() {
        renderPanel(newFolderStore());

        submitWithLimit("20000");

        tester.assertNoErrorMessage();
        Map<String, Serializable> saved = savedConnectionParameters();
        assertThat(saved).containsEntry("cog.listing.limit", "20000");
    }

    @Test
    void savingAnEmptiedFieldRemovesTheListingLimit() {
        CoverageStoreInfo store = newFolderStore();
        store.getConnectionParameters().put("cog.listing.limit", "20000");
        renderPanel(store);

        submitWithLimit("");

        tester.assertNoErrorMessage();
        Map<String, Serializable> saved = savedConnectionParameters();
        assertThat(saved).doesNotContainKey("cog.listing.limit");
    }

    @Test
    void savingAStoreHoldingAnUnreadableListingLimitRemovesIt() {
        CoverageStoreInfo store = newFolderStore();
        store.getConnectionParameters().put("cog.listing.limit", "many");
        renderPanel(store);

        FormTester untouchedForm = tester.newFormTester(FORM_PATH);
        untouchedForm.submit();

        tester.assertNoErrorMessage();
        Map<String, Serializable> saved = savedConnectionParameters();
        assertThat(saved).doesNotContainKey("cog.listing.limit");
    }

    @Test
    void savingAStoreHoldingAnEnvironmentPlaceholderKeepsIt() {
        CoverageStoreInfo store = newFolderStore();
        store.getConnectionParameters().put("cog.listing.limit", "${COG_LIMIT}");
        renderPanel(store);

        FormTester untouchedForm = tester.newFormTester(FORM_PATH);
        untouchedForm.submit();

        tester.assertNoErrorMessage();
        Map<String, Serializable> saved = savedConnectionParameters();
        assertThat(saved).containsEntry("cog.listing.limit", "${COG_LIMIT}");
    }

    static Stream<String> entriesOtherThanAWholeNumberAboveZero() {
        return Stream.of("0", "-5", "1.5", "many");
    }

    @ParameterizedTest
    @MethodSource("entriesOtherThanAWholeNumberAboveZero")
    void rejectsAListingLimitOtherThanAWholeNumberAboveZero(String entered) {
        renderPanel(newFolderStore());

        submitWithLimit(entered);

        FormComponent<?> limitField = submittedLimitField();
        assertThat(limitField.hasErrorMessage())
                .as("the listing limit field reports the entry")
                .isTrue();
        Map<String, Serializable> saved = savedConnectionParameters();
        assertThat(saved).doesNotContainKey("cog.listing.limit");
    }

    private CogCoverageStoreEditPanel renderPanel(CoverageStoreInfo storeInfo) {
        Form<CoverageStoreInfo> form = new Form<>(FORM_PATH, new Model<>(storeInfo));
        CogCoverageStoreEditPanel panel = new CogCoverageStoreEditPanel("panel", form);
        form.add(panel);
        tester.startComponentInPage(form);
        return panel;
    }

    /**
     * The lookup installed by GeoServer at startup: a bare tester reads no {@code GeoServerApplication.properties}. The
     * session is set to English, because a session takes the locale of the machine and the tests compare the rendered
     * text with the default bundle.
     */
    private void lookUpLabelsAsGeoServerDoes() {
        ResourceSettings resources = tester.getApplication().getResourceSettings();
        resources.setResourceStreamLocator(new GeoServerResourceStreamLocator());
        List<IStringResourceLoader> loaders = resources.getStringResourceLoaders();
        loaders.add(0, new GeoServerStringResourceLoader());
        tester.getSession().setLocale(Locale.ENGLISH);
    }

    private void submitWithLimit(String entered) {
        FormTester formTester = tester.newFormTester(FORM_PATH);
        formTester.setValue(LIMIT_FIELD_PATH, entered);
        formTester.submit();
    }

    private FormComponent<?> submittedLimitField() {
        Form<CoverageStoreInfo> form = submittedForm();
        ParamPanel<?> limitPanel = (ParamPanel<?>) form.get(LIMIT_PANEL_PATH);
        return limitPanel.getFormComponent();
    }

    /** The input tag of the listing limit in the last response. */
    private TagTester renderedLimitInput() {
        TagTester limitPanel = tester.getTagByWicketId("listingLimitPanel");
        return limitPanel.getChild("wicket:id", "paramValue");
    }

    /** The offset of the tag of a component in the last response, negative when the component did not render. */
    private int renderedPositionOf(String wicketId) {
        String rendered = tester.getLastResponseAsString();
        return rendered.indexOf("wicket:id=\"" + wicketId + "\"");
    }

    private Map<String, Serializable> savedConnectionParameters() {
        Form<CoverageStoreInfo> form = submittedForm();
        CoverageStoreInfo store = form.getModelObject();
        return store.getConnectionParameters();
    }

    @SuppressWarnings("unchecked")
    private Form<CoverageStoreInfo> submittedForm() {
        Page page = tester.getLastRenderedPage();
        return (Form<CoverageStoreInfo>) page.get(FORM_PATH);
    }

    /** The URL is the one required field of the form: a save without it stops before the listing limit is stored. */
    private static CoverageStoreInfo newFolderStore() {
        CoverageStoreInfo store = newStore();
        store.setURL("s3://bucket/prefix/");
        return store;
    }

    private static CoverageStoreInfo newStore() {
        return new CoverageStoreInfoImpl(null);
    }

    private static Properties labels() throws IOException {
        return labels("GeoServerApplication.properties");
    }

    /** The entries of the bundles of that name on the classpath, merged as GeoServer merges them. */
    private static Properties labels(String bundle) throws IOException {
        Properties labels = new Properties();
        Enumeration<URL> resources =
                CogCoverageStoreEditPanel.class.getClassLoader().getResources(bundle);
        while (resources.hasMoreElements()) {
            try (InputStream in = resources.nextElement().openStream()) {
                labels.load(in);
            }
        }
        return labels;
    }
}
