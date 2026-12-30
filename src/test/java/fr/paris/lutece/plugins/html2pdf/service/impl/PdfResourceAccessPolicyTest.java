/*
 * Copyright (c) 2002-2022, City of Paris
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions
 * are met:
 *
 *  1. Redistributions of source code must retain the above copyright notice
 *     and the following disclaimer.
 *
 *  2. Redistributions in binary form must reproduce the above copyright notice
 *     and the following disclaimer in the documentation and/or other materials
 *     provided with the distribution.
 *
 *  3. Neither the name of 'Mairie de Paris' nor 'Lutece' nor the names of its
 *     contributors may be used to endorse or promote products derived from
 *     this software without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDERS OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 *
 * License 1.0
 */
package fr.paris.lutece.plugins.html2pdf.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpServer;

import fr.paris.lutece.test.mocks.MockHttpServletRequest;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Whitelist of the resources read while rendering a PDF (decision 25/11: base = webapp directory + whitelist)
 */
public class PdfResourceAccessPolicyTest
{
    @TempDir
    Path _root;

    private PdfResourceAccessPolicy policy( ) throws Exception
    {
        Path webapp = Files.createDirectories( _root.resolve( "webapp/images" ) ).getParent( );
        return new PdfResourceAccessPolicy( webapp.toString( ), List.of( "https://www.example.org/site/", "http://bo.example.org:8080/site/" ) );
    }

    @Test
    public void testBaseUriIsTheWebappDirectory( ) throws Exception
    {
        PdfResourceAccessPolicy policy = policy( );
        String strExpected = _root.resolve( "webapp" ).toRealPath( ).toUri( ).toString( );
        assertEquals( strExpected.endsWith( "/" ) ? strExpected : strExpected + "/", policy.getBaseUri( ) );
        assertTrue( policy.getBaseUri( ).endsWith( "/" ) );
    }

    @Test
    public void testAllowed( ) throws Exception
    {
        PdfResourceAccessPolicy policy = policy( );
        String strWebapp = policy.getBaseUri( );
        assertTrue( policy.isAllowed( "data:image/png;base64,AAAA" ) );
        assertTrue( policy.isAllowed( strWebapp + "images/logo.png" ) );
        assertTrue( policy.isAllowed( "https://www.example.org/site/image?resource_type=image_resource&id=1" ) );
        assertTrue( policy.isAllowed( "https://WWW.example.org:443/site/document?id=2" ) );
        assertTrue( policy.isAllowed( "http://bo.example.org:8080/site/images/x.png" ) );
    }

    @Test
    public void testRefused( ) throws Exception
    {
        PdfResourceAccessPolicy policy = policy( );
        String strWebapp = policy.getBaseUri( );
        assertFalse( policy.isAllowed( strWebapp + "../outside.png" ) );
        assertFalse( policy.isAllowed( "file:///etc/passwd" ) );
        assertFalse( policy.isAllowed( "http://169.254.169.254/latest/meta-data/" ) );
        assertFalse( policy.isAllowed( "http://www.example.org/site/x.png" ), "other scheme/port than the site" );
        assertFalse( policy.isAllowed( "https://www.example.org:8443/x.png" ) );
        assertFalse( policy.isAllowed( "https://user@www.example.org/x.png" ) );
        assertFalse( policy.isAllowed( "jar:file:/tmp/a.jar!/x.png" ) );
        assertFalse( policy.isAllowed( "ftp://www.example.org/x.png" ) );
        assertFalse( policy.isAllowed( "/images/x.png" ) );
        assertFalse( policy.isAllowed( "" ) );
    }

    @Test
    public void testTheLogHoldsNeitherThePathNorTheParameters( )
    {
        assertEquals( "https://www.example.org", PdfResourceAccessPolicy.describe( "https://user@www.example.org/canary/x.png?name=canary#canary" ) );
        assertEquals( "file:", PdfResourceAccessPolicy.describe( "file:///home/canary" ) );
        assertEquals( "relative URL /images/logo.png", PdfResourceAccessPolicy.describe( "/images/logo.png?key=canary" ) );
        assertEquals( "relative URL", PdfResourceAccessPolicy.describe( "/images/%C3%A9canary" ) );
        assertEquals( "other scheme", PdfResourceAccessPolicy.describe( "canary:x" ) );
        assertEquals( "URL that cannot be read", PdfResourceAccessPolicy.describe( "http://canary canary" ) );
        assertEquals( "relative URL", PdfResourceAccessPolicy.describe( null ) );
    }

    private static HttpServletRequest request( String strScheme, String strHost, int nPort )
    {
        return request( strScheme, strHost, nPort, 8080 );
    }

    private static HttpServletRequest request( String strScheme, String strHost, int nPort, int nLocalPort )
    {
        return new MockHttpServletRequest( )
        {
            @Override
            public String getScheme( )
            {
                return strScheme;
            }

            @Override
            public String getServerName( )
            {
                return strHost;
            }

            @Override
            public int getServerPort( )
            {
                return nPort;
            }

            @Override
            public int getLocalPort( )
            {
                return nLocalPort;
            }
        };
    }

    private PdfResourceAccessPolicy site( HttpServletRequest request, Map<String, String> mapProperties )
    {
        return PdfResourceAccessPolicy.ofSite( _root.toString( ), request, mapProperties::get );
    }

    @Test
    public void testTheConfiguredUrlsAreTheSite( )
    {
        Map<String, String> mapProperties = Map.of( "lutece.base.url", "http://base.example.org/site", "lutece.prod.url", "https://www.example.org/site/",
                "lutece.admin.prod.url", "https://bo.example.org:8443/site" );
        for ( HttpServletRequest request : new HttpServletRequest [ ] { null, request( "http", "other.example.org", 80 ) } )
        {
            PdfResourceAccessPolicy policy = site( request, mapProperties );
            assertTrue( policy.isAllowed( "http://base.example.org/x.png" ) );
            assertTrue( policy.isAllowed( "https://www.example.org/x.png" ) );
            assertTrue( policy.isAllowed( "https://bo.example.org:8443/x.png" ) );
            assertFalse( policy.isAllowed( "http://other.example.org/x.png" ), "the host of the request is not one of the site" );
        }
    }

    @Test
    public void testWithoutConfigurationOnlyTheLocalResourcesAreRead( )
    {
        PdfResourceAccessPolicy policy = site( request( "http", "other.example.org", 80 ), Map.of( ) );
        assertFalse( policy.isAllowed( "http://other.example.org/x.png" ) );
        assertTrue( policy.isAllowed( policy.getBaseUri( ) + "x.png" ) );
        assertTrue( policy.isAllowed( "data:image/png;base64,AAAA" ) );
    }

    @Test
    public void testTheRequestOfAConfiguredHost( )
    {
        // behind a proxy, the server may see http while the configured URL is in https
        Map<String, String> mapProperties = Map.of( "lutece.prod.url", "https://www.example.org/site/", "lutece.admin.prod.url", "https://bo.example.org:8443/" );
        assertTrue( site( request( "http", "WWW.example.org", 80 ), mapProperties ).isAllowed( "http://www.example.org/x.png" ) );
        assertTrue( site( request( "http", "bo.example.org", 8443 ), mapProperties ).isAllowed( "http://bo.example.org:8443/x.png" ) );
        assertFalse( site( request( "http", "www.example.org", 9200 ), mapProperties ).isAllowed( "http://www.example.org:9200/x.png" ),
                "the port comes from the client too" );
        assertFalse( site( request( "http", "www.example.org", 8443 ), mapProperties ).isAllowed( "http://www.example.org:8443/x.png" ),
                "the port of another host" );
    }

    @Test
    public void testTheRequestOfAnAllowedHost( )
    {
        Map<String, String> mapProperties = Map.of( "lutece.security.allowedHosts", "www.example.org, Local.example.org:9090" );
        assertTrue( site( request( "https", "www.example.org", 443 ), mapProperties ).isAllowed( "https://www.example.org/x.png" ) );
        assertTrue( site( request( "http", "local.example.org", 9090 ), mapProperties ).isAllowed( "http://local.example.org:9090/x.png" ) );
        assertFalse( site( request( "http", "www.example.org", 9090 ), mapProperties ).isAllowed( "http://www.example.org:9090/x.png" ) );
        assertFalse( site( request( "http", "local.example.org", 80 ), mapProperties ).isAllowed( "http://local.example.org/x.png" ) );
        assertFalse( site( request( "http", "other.example.org", 80 ), mapProperties ).isAllowed( "http://other.example.org/x.png" ) );
        assertFalse( site( request( "http", "other.example.org", 80 ), mapProperties ).isAllowed( "http://www.example.org/x.png" ),
                "an allowed host is not a URL of the site by itself" );
    }

    @Test
    public void testThePortOfTheServer( )
    {
        Map<String, String> mapProperties = Map.of( "lutece.security.allowedHosts", "localhost" );
        assertTrue( site( request( "http", "localhost", 9080, 9080 ), mapProperties ).isAllowed( "http://localhost:9080/x.png" ) );
        assertFalse( site( request( "http", "localhost", 9200, 9080 ), mapProperties ).isAllowed( "http://localhost:9200/x.png" ) );
        assertFalse( site( request( "http", "other.example.org", 9080, 9080 ), mapProperties ).isAllowed( "http://other.example.org:9080/x.png" ) );
    }

    @Test
    public void testTheVirtualHostsAreTheSite( )
    {
        // the request does not say which virtual host was chosen at the sign-in
        Map<String, String> mapProperties = Map.of( "virtualHostKeys", "one, two", "virtualHost.one.baseUrl", "https://one.example.org/", "virtualHost.two.baseUrl",
                "https://two.example.org/site", "virtualHost.three.baseUrl", "https://three.example.org/" );
        PdfResourceAccessPolicy policy = site( request( "https", "other.example.org", 443 ), mapProperties );
        assertTrue( policy.isAllowed( "https://one.example.org/x.png" ) );
        assertTrue( policy.isAllowed( "https://two.example.org/x.png" ) );
        assertFalse( policy.isAllowed( "https://three.example.org/x.png" ), "its key is not declared" );
        assertFalse( policy.isAllowed( "https://other.example.org/x.png" ) );
    }

    @Test
    public void testOnlyADirectAnswerIsRead( ) throws Exception
    {
        AtomicInteger nOther = new AtomicInteger( );
        HttpServer other = server( );
        HttpServer server = server( );
        try
        {
            other.createContext( "/", exchange -> {
                nOther.incrementAndGet( );
                exchange.sendResponseHeaders( 200, -1 );
                exchange.close( );
            } );
            server.createContext( "/image", exchange -> {
                exchange.sendResponseHeaders( 200, 3 );
                try ( OutputStream out = exchange.getResponseBody( ) )
                {
                    out.write( new byte [ ] { 1, 2, 3 } );
                }
            } );
            server.createContext( "/moved", exchange -> {
                exchange.getResponseHeaders( ).add( "Location", "http://127.0.0.1:" + other.getAddress( ).getPort( ) + "/" );
                exchange.sendResponseHeaders( 302, 5 );
                try ( OutputStream out = exchange.getResponseBody( ) )
                {
                    out.write( new byte [ 5 ] );
                }
            } );
            server.createContext( "/slow", exchange -> {
                try
                {
                    Thread.sleep( 3000 );
                }
                catch( InterruptedException e )
                {
                    Thread.currentThread( ).interrupt( );
                }
                exchange.close( );
            } );
            String strSite = "http://127.0.0.1:" + server.getAddress( ).getPort( );
            PdfResourceAccessPolicy policy = site( null, Map.of( "lutece.prod.url", strSite, "htmltopdf.resource.readTimeout", "300" ) );

            assertNotNull( policy.getUrl( strSite + "/image" ).getStream( ) );
            assertNull( policy.getUrl( strSite + "/moved" ).getStream( ), "a redirection is not read" );
            assertEquals( 0, nOther.get( ), "the target of the redirection is not called" );
            assertNull( policy.getUrl( strSite + "/missing" ).getStream( ) );
            long lStart = System.nanoTime( );
            assertNull( policy.getUrl( strSite + "/slow" ).getStream( ) );
            assertTrue( ( System.nanoTime( ) - lStart ) / 1_000_000 < 2500, "the reading has a time limit" );
        }
        finally
        {
            server.stop( 0 );
            other.stop( 0 );
        }
    }

    private static HttpServer server( ) throws Exception
    {
        HttpServer server = HttpServer.create( new InetSocketAddress( "127.0.0.1", 0 ), 0 );
        server.start( );
        return server;
    }
}
