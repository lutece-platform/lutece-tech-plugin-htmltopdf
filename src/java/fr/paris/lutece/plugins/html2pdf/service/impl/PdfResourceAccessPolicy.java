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

import java.util.regex.Pattern;
import fr.paris.lutece.portal.service.util.RepeatedErrorLog;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.UnaryOperator;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.openhtmltopdf.extend.FSStream;
import com.openhtmltopdf.extend.FSStreamFactory;
import com.openhtmltopdf.outputdevice.helper.ExternalResourceType;

import fr.paris.lutece.portal.service.util.AppPathService;
import fr.paris.lutece.portal.service.util.AppPropertiesService;
import fr.paris.lutece.portal.web.LocalVariables;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Resources an HTML document rendered to PDF may read (images, style sheets, fonts): the rendering runs on the server, so
 * the HTML must not make it read local files or call internal services. Allowed: {@code data:} URLs, {@code file:} URLs
 * of files inside the webapp directory (after normalisation and resolution of symbolic links), and {@code http(s):} URLs of
 * the site's own host (resources served by servlets, e.g. {@code image?resource_type=...}). Everything else is refused: the
 * resource is skipped (warning in the log) and the PDF is still produced.
 * <p>
 * The host of the site comes from the configuration: {@code lutece.base.url}, {@code lutece.prod.url}, {@code lutece.admin.prod.url} and the
 * urls of the virtual hosts. The url of the current request is added only when its host is one of them or is listed in
 * {@code lutece.security.allowedHosts}. On a site without any of these properties, no {@code http(s):} URL is read.
 * </p>
 * <p>
 * A redirection is not followed. The connection and the reading have a time limit: {@code htmltopdf.resource.connectTimeout} and
 * {@code htmltopdf.resource.readTimeout}, in milliseconds.
 * </p>
 */
public final class PdfResourceAccessPolicy implements BiPredicate<String, ExternalResourceType>, FSStreamFactory
{
    /** Protocols whose streams are opened through the policy (images are loaded without the access control) */
    static final String [ ] PROTOCOLS = {
            "file", "jar", "ftp", "http", "https", "netdoc", "mailto", "gopher"
    };

    private static final Logger LOGGER = LogManager.getLogger( "lutece.application" );
    private static final RepeatedErrorLog RESOURCE_ERRORS = new RepeatedErrorLog( LOGGER );
    private static final String RELATIVE_URL = "relative URL";
    private static final Pattern PATTERN_PLAIN_PATH = Pattern.compile( "[A-Za-z0-9._/-]{1,150}" );
    private static final Set<String> LOGGED_SCHEMES = Set.of( "http", "https", "file", "data", "ftp" );
    private static final String SCHEME_DATA = "data";
    private static final String SCHEME_FILE = "file";
    private static final String SCHEME_HTTP = "http";
    private static final String SCHEME_HTTPS = "https";
    private static final String PROPERTY_BASE_URL = "lutece.base.url";
    private static final String PROPERTY_PROD_URL = "lutece.prod.url";
    private static final String PROPERTY_ADMIN_PROD_URL = "lutece.admin.prod.url";
    private static final String PROPERTY_ALLOWED_HOSTS = "lutece.security.allowedHosts";
    private static final String PROPERTY_VIRTUAL_HOST_KEYS = "virtualHostKeys";
    private static final String PROPERTY_VIRTUAL_HOST = "virtualHost.";
    private static final String SUFFIX_BASE_URL = ".baseUrl";
    private static final String PROPERTY_CONNECT_TIMEOUT = "htmltopdf.resource.connectTimeout";
    private static final String PROPERTY_READ_TIMEOUT = "htmltopdf.resource.readTimeout";
    private static final int DEFAULT_CONNECT_TIMEOUT = 5000;
    private static final int DEFAULT_READ_TIMEOUT = 10000;

    private final Path _webappRoot;
    private final Set<String> _setSiteAuthorities;
    private String _strUnknownRequestHost;
    private int _nConnectTimeout = DEFAULT_CONNECT_TIMEOUT;
    private int _nReadTimeout = DEFAULT_READ_TIMEOUT;

    /**
     * Constructor
     *
     * @param strWebappPath
     *            the webapp directory
     * @param collectionSiteUrls
     *            the URLs of the site (base and production URLs): their host and port may be read through http(s)
     */
    public PdfResourceAccessPolicy( String strWebappPath, Collection<String> collectionSiteUrls )
    {
        _webappRoot = realPath( strWebappPath );
        _setSiteAuthorities = new HashSet<>( );
        for ( String strUrl : collectionSiteUrls )
        {
            String strAuthority = authority( strUrl );
            if ( strAuthority != null )
            {
                _setSiteAuthorities.add( strAuthority );
            }
        }
    }

    /**
     * The policy of the running site: its webapp directory and its configured URLs
     *
     * @return the policy
     */
    public static PdfResourceAccessPolicy ofSite( )
    {
        return ofSite( AppPathService.getWebAppPath( ), LocalVariables.getRequest( ), AppPropertiesService::getProperty );
    }

    /**
     * The policy of a site
     *
     * @param strWebappPath
     *            the webapp directory
     * @param request
     *            the current request, or null (daemon)
     * @param properties
     *            gives the value of a property, or null
     * @return the policy
     */
    static PdfResourceAccessPolicy ofSite( String strWebappPath, HttpServletRequest request, UnaryOperator<String> properties )
    {
        Set<String> setUrls = new HashSet<>( );
        setUrls.add( properties.apply( PROPERTY_BASE_URL ) );
        setUrls.add( properties.apply( PROPERTY_PROD_URL ) );
        setUrls.add( properties.apply( PROPERTY_ADMIN_PROD_URL ) );

        // all of them: the virtual host chosen at the sign-in is not in each request
        for ( String strKey : StringUtils.split( StringUtils.defaultString( properties.apply( PROPERTY_VIRTUAL_HOST_KEYS ) ), ',' ) )
        {
            setUrls.add( properties.apply( PROPERTY_VIRTUAL_HOST + strKey.trim( ) + SUFFIX_BASE_URL ) );
        }

        PdfResourceAccessPolicy policy = new PdfResourceAccessPolicy( strWebappPath, setUrls );
        policy._nConnectTimeout = timeout( properties.apply( PROPERTY_CONNECT_TIMEOUT ), DEFAULT_CONNECT_TIMEOUT );
        policy._nReadTimeout = timeout( properties.apply( PROPERTY_READ_TIMEOUT ), DEFAULT_READ_TIMEOUT );
        if ( request != null )
        {
            policy.addRequest( request, properties.apply( PROPERTY_ALLOWED_HOSTS ) );
        }
        return policy;
    }

    /**
     * Adds the URL of the request to the URLs of the site, when its host is known: the scheme seen by the server is not always the one of the configured URL
     * (proxy). The port comes from the client as the host does: it is accepted when it is the default one, the one of the configured URL, a listed one, or the
     * one the server really received the request on.
     *
     * @param request
     *            the request
     * @param strAllowedHosts
     *            the allowed hosts ({@code host} or {@code host:port}, comma separated), may be null
     */
    private void addRequest( HttpServletRequest request, String strAllowedHosts )
    {
        String strHost = StringUtils.lowerCase( request.getServerName( ), Locale.ROOT );
        String strAuthority = authority( request.getScheme( ) + "://" + strHost + ":" + request.getServerPort( ) );
        if ( strHost == null || strAuthority == null )
        {
            return;
        }
        String strHostAndPort = strHost + ":" + request.getServerPort( );
        boolean bOwnPort = request.getServerPort( ) == defaultPort( StringUtils.lowerCase( request.getScheme( ), Locale.ROOT ) )
                || request.getServerPort( ) == request.getLocalPort( );
        Set<String> setAllowedHosts = new HashSet<>( );
        for ( String strAllowed : StringUtils.split( StringUtils.defaultString( strAllowedHosts ), ',' ) )
        {
            setAllowedHosts.add( strAllowed.trim( ).toLowerCase( Locale.ROOT ) );
        }

        boolean bKnownHost = setAllowedHosts.contains( strHost ) || _setSiteAuthorities.stream( ).anyMatch( s -> strHost.equals( URI.create( s ).getHost( ) ) );
        boolean bKnownPort = setAllowedHosts.contains( strHostAndPort ) || _setSiteAuthorities.stream( ).anyMatch( s -> s.endsWith( "://" + strHostAndPort ) );

        if ( bKnownPort || ( bKnownHost && bOwnPort ) )
        {
            _setSiteAuthorities.add( strAuthority );
        }
        else
        {
            _strUnknownRequestHost = strHost;
        }
    }

    private static int timeout( String strValue, int nDefault )
    {
        // 0 would mean no limit
        int nValue = NumberUtils.toInt( StringUtils.trim( strValue ), nDefault );
        return nValue > 0 ? nValue : nDefault;
    }

    private static int defaultPort( String strScheme )
    {
        return SCHEME_HTTPS.equals( strScheme ) ? 443 : 80;
    }

    /**
     * The base URI of the rendered document: the webapp directory, so that relative URLs designate its files
     *
     * @return the base URI, or null if the webapp directory is not known
     */
    public String getBaseUri( )
    {
        if ( _webappRoot == null )
        {
            return null;
        }
        String strUri = _webappRoot.toUri( ).toString( );
        return strUri.endsWith( "/" ) ? strUri : strUri + "/";
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public boolean test( String strUri, ExternalResourceType type )
    {
        boolean bAllowed = isAllowed( strUri );
        if ( !bAllowed && isHostOfTheRequest( strUri ) )
        {
            // the host is not written: the client chooses it
            RESOURCE_ERRORS.warnWithoutException( "refused.requestHost",
                    "PDF rendering: resource refused, the host and the port of the request are not those of the site. If it is the host of the site, set lutece.prod.url "
                            + "and lutece.admin.prod.url, or add it to lutece.security.allowedHosts" );
        }
        else if ( !bAllowed )
        {
            RESOURCE_ERRORS.warnWithoutException( "refused." + describeHost( strUri ), "PDF rendering: resource refused (" + type + "): " + describe( strUri ) );
        }
        return bAllowed;
    }

    /**
     * {@inheritDoc}
     * <p>
     * Opens the resource if the policy allows it; a refused resource gives no stream (the renderer skips it).
     * </p>
     */
    @Override
    public FSStream getUrl( String strUri )
    {
        if ( !test( strUri, null ) )
        {
            return new UrlStream( null, 0, 0 );
        }
        return new UrlStream( strUri, _nConnectTimeout, _nReadTimeout );
    }

    private boolean isHostOfTheRequest( String strUri )
    {
        if ( _strUnknownRequestHost == null )
        {
            return false;
        }
        try
        {
            return _strUnknownRequestHost.equalsIgnoreCase( new URI( StringUtils.defaultString( strUri ) ).getHost( ) );
        }
        catch( URISyntaxException e )
        {
            return false;
        }
    }

    /**
     * Describes a resource for the log: the document may hold what a user typed, so only the path of a resource of the site is written, when it is a plain
     * one, and never the parameters
     *
     * @param strUri
     *            the URI of the resource
     * @return its scheme and its host, or its path when it is relative
     */
    static String describe( String strUri )
    {
        String strPath = StringUtils.defaultString( strUri ).replaceFirst( "[?#].*$", "" );
        String strHost = describeHost( strUri );
        return RELATIVE_URL.equals( strHost ) && PATTERN_PLAIN_PATH.matcher( strPath ).matches( ) ? strHost + " " + strPath : strHost;
    }

    private static String describeHost( String strUri )
    {
        try
        {
            URI uri = new URI( StringUtils.defaultString( strUri ).replaceFirst( "[?#].*$", "" ) );
            if ( uri.getScheme( ) == null )
            {
                return RELATIVE_URL;
            }
            String strScheme = uri.getScheme( ).toLowerCase( Locale.ROOT );
            return LOGGED_SCHEMES.contains( strScheme ) ? strScheme + ":" + ( uri.getHost( ) == null ? "" : "//" + uri.getHost( ) ) : "other scheme";
        }
        catch( URISyntaxException e )
        {
            return "URL that cannot be read";
        }
    }

    /**
     * Stream of an allowed URL, opened on demand
     */
    private static final class UrlStream implements FSStream
    {
        private final String _strUri;
        private final int _nConnect;
        private final int _nRead;

        private UrlStream( String strUri, int nConnectTimeout, int nReadTimeout )
        {
            _strUri = strUri;
            _nConnect = nConnectTimeout;
            _nRead = nReadTimeout;
        }

        @Override
        public InputStream getStream( )
        {
            if ( _strUri == null )
            {
                return null;
            }
            try
            {
                URLConnection connection = new URL( _strUri ).openConnection( );
                connection.setConnectTimeout( _nConnect );
                connection.setReadTimeout( _nRead );
                if ( connection instanceof HttpURLConnection httpConnection )
                {
                    // the target of a redirection is not checked by the policy: only a direct answer is read
                    httpConnection.setInstanceFollowRedirects( false );
                    int nStatus = httpConnection.getResponseCode( );
                    if ( nStatus != HttpURLConnection.HTTP_OK )
                    {
                        httpConnection.disconnect( );
                        RESOURCE_ERRORS.warnWithoutException( "unreadable." + nStatus, "PDF rendering: resource not readable: " + describe( _strUri ) + " (status " + nStatus
                                + ( nStatus / 100 == 3 ? ": it answers with a redirection, which is not followed)" : ")" ) );
                        return null;
                    }
                }
                return connection.getInputStream( );
            }
            catch( IOException e )
            {
                RESOURCE_ERRORS.warnWithoutException( "unreadable", "PDF rendering: resource not readable: " + describe( _strUri ) + " (" + e.getClass( ).getName( ) + ")", e );
                return null;
            }
        }

        @Override
        public Reader getReader( )
        {
            InputStream stream = getStream( );
            return stream == null ? null : new InputStreamReader( stream, StandardCharsets.UTF_8 );
        }
    }

    /**
     * Tells whether a resolved URI may be read
     *
     * @param strUri
     *            the URI
     * @return true if allowed
     */
    boolean isAllowed( String strUri )
    {
        if ( StringUtils.isBlank( strUri ) )
        {
            return false;
        }
        if ( StringUtils.startsWithIgnoreCase( strUri, SCHEME_DATA + ":" ) )
        {
            return true;
        }
        URI uri;
        try
        {
            uri = new URI( strUri );
        }
        catch( URISyntaxException e )
        {
            return false;
        }
        String strScheme = StringUtils.lowerCase( uri.getScheme( ), Locale.ROOT );
        if ( SCHEME_FILE.equals( strScheme ) )
        {
            return isWebappFile( uri );
        }
        if ( SCHEME_HTTP.equals( strScheme ) || SCHEME_HTTPS.equals( strScheme ) )
        {
            String strAuthority = authority( strUri );
            return strAuthority != null && _setSiteAuthorities.contains( strAuthority );
        }
        return false;
    }

    private boolean isWebappFile( URI uri )
    {
        if ( _webappRoot == null )
        {
            return false;
        }
        try
        {
            Path path = Paths.get( uri ).normalize( );
            if ( !path.startsWith( _webappRoot ) )
            {
                return false;
            }
            // a symbolic link must not lead out of the webapp; a missing file is not read anyway
            return !Files.exists( path ) || path.toRealPath( ).startsWith( _webappRoot );
        }
        catch( IllegalArgumentException | IOException | SecurityException e )
        {
            return false;
        }
    }

    private static Path realPath( String strPath )
    {
        if ( StringUtils.isBlank( strPath ) )
        {
            return null;
        }
        Path path = Paths.get( strPath ).toAbsolutePath( ).normalize( );
        try
        {
            return path.toRealPath( );
        }
        catch( IOException e )
        {
            return path;
        }
    }

    /**
     * Scheme, host and port of an http(s) URL, lower case, default port made explicit
     *
     * @param strUrl
     *            the URL
     * @return the authority, or null if the URL is not an absolute http(s) URL
     */
    private static String authority( String strUrl )
    {
        if ( StringUtils.isBlank( strUrl ) )
        {
            return null;
        }
        try
        {
            URI uri = new URI( strUrl.trim( ) );
            String strScheme = StringUtils.lowerCase( uri.getScheme( ), Locale.ROOT );
            String strHost = StringUtils.lowerCase( uri.getHost( ), Locale.ROOT );
            if ( strHost == null || !( SCHEME_HTTP.equals( strScheme ) || SCHEME_HTTPS.equals( strScheme ) ) || uri.getUserInfo( ) != null )
            {
                return null;
            }
            int nPort = uri.getPort( ) != -1 ? uri.getPort( ) : defaultPort( strScheme );
            return strScheme + "://" + strHost + ":" + nPort;
        }
        catch( URISyntaxException e )
        {
            return null;
        }
    }
}
