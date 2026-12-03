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

import java.io.File;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.Objects;

import org.eclipse.jetty.ee10.webapp.WebAppContext;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;

/**
 * Runs the full GeoServer web application with this plugin on the classpath, for trying the COG store from an IDE
 * without deploying a war. It serves the minimal {@code web.xml} bundled under {@code src/test/resources/webapp}, on
 * the port given by {@code -Djetty.port}, 8080 by default.
 */
public final class StartGeoServer {

    private StartGeoServer() {}

    @SuppressWarnings("java:S106") // a console launcher; System.out is the intended user channel
    public static void main(String... args) throws Exception {

        Server server = new Server();
        HttpConfiguration httpConfig = new HttpConfiguration();
        ServerConnector http = new ServerConnector(server, new HttpConnectionFactory(httpConfig));
        http.setPort(Integer.getInteger("jetty.port", 8080));
        http.setIdleTimeout(60L * 60L * 1000L);
        server.setConnectors(new Connector[] {http});

        WebAppContext webAppContext = webAppContext();
        server.setHandler(webAppContext);

        server.start();
        System.out.println("GeoServer running at http://localhost:%d/geoserver".formatted(http.getPort()));
    }

    private static WebAppContext webAppContext() throws URISyntaxException {
        File webapp = resolveWebapp();
        WebAppContext webAppContext = new WebAppContext();
        webAppContext.setContextPath("/geoserver");
        webAppContext.setWar(webapp.getAbsolutePath());
        webAppContext.setTempDirectory(new File("target/geoserver-work"));
        webAppContext.setMaxFormContentSize(5 * 1024 * 1024);
        webAppContext.setMaxFormKeys(2000);
        return webAppContext;
    }

    private static File resolveWebapp() throws URISyntaxException {
        URL bundled =
                Objects.requireNonNull(StartGeoServer.class.getClassLoader().getResource("webapp/WEB-INF/web.xml"));
        File webInf = new File(bundled.toURI()).getParentFile();
        return webInf.getParentFile();
    }
}
