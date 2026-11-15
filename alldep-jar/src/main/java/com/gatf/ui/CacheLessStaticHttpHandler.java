/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.ui;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.apache.commons.io.FileUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.gatf.ui.http.ErrorPage;
import com.gatf.ui.http.GatfHttpHandler;
import com.gatf.ui.http.GatfRequest;
import com.gatf.ui.http.GatfResponse;
import com.gatf.ui.http.HttpStatus;
import com.gatf.ui.http.Method;
import com.gatf.ui.http.MimeTypes;

/**
 * Static HTTP Handler which does not cache files.
 * 
 * @author Sumeet Chhetri
 *
 */
public class CacheLessStaticHttpHandler implements GatfHttpHandler {
	
	private static final Logger LOGGER = LogManager.getLogger(CacheLessStaticHttpHandler.class);

	protected final List<File> docRoots = new ArrayList<File>();
	
	private boolean isAuthMode = false;

	/** Δ240b: see {@link #redirectBarePrefix()}. */
	private boolean barePrefixRedirect = false;
	
	public CacheLessStaticHttpHandler(boolean isAuthMode, String docRoot) {
		this.isAuthMode = isAuthMode;
    	if (docRoot == null) {
            throw new NullPointerException("docRoot can't be null");
        }

        final File file = new File(docRoot);
        this.docRoots.add(file);
	}
	
	public CacheLessStaticHttpHandler(boolean isAuthMode, String... docRoots) {
		this.isAuthMode = isAuthMode;
		if (docRoots != null) {
            for (String docRoot : docRoots) {
            	if (docRoot == null) {
                    throw new NullPointerException("docRoot can't be null");
                }

                final File file = new File(docRoot);
                this.docRoots.add(file);
            }
        }
	}

	/**
     * Δ220: what Grizzly's StaticHttpHandler did around {@link #handle}: the path under the handler's prefix, decoded;
     * a path with {@code ..} or a file that is not there answers 404.
     */
    @Override
    public void service(GatfRequest request, GatfResponse response) throws Exception {
        if (barePrefixRedirect && redirectToSlash(request, response)) {
            return;
        }
        String uri = relativeUri(request);
        if (uri == null || !handle(uri, request, response)) {
            ErrorPage.send(response, 404);
        }
    }

    /**
     * Δ240b: the mount path without its slash ({@code /app}) answers {@code 301} to {@code /app/}, query kept, instead
     * of 404. Opt-in per mount: the web console's {@code /app} mount uses it; the report files served through
     * {@link GatfReportsHandler} keep their 404.
     */
    public CacheLessStaticHttpHandler redirectBarePrefix() {
        this.barePrefixRedirect = true;
        return this;
    }

    /** GET/HEAD of exactly the mount path: answers 301 to the path plus "/" and returns true. */
    static boolean redirectToSlash(GatfRequest request, GatfResponse response) {
        String cp = request.getContextPath();
        if (cp == null || cp.isEmpty() || cp.equals("/") || !cp.equals(request.getRequestURI())) {
            return false;
        }
        if (!Method.GET.equals(request.getMethod()) && !Method.HEAD.equals(request.getMethod())) {
            return false;
        }
        String q = request.getQueryString();
        String location = cp + "/" + (q == null || q.isEmpty() || q.indexOf('\r') >= 0 || q.indexOf('\n') >= 0 ? "" : "?" + q);
        response.setStatus(301);
        response.setHeader("Location", location);
        response.setContentLength(0);
        return true;
    }

    static String relativeUri(GatfRequest request) {
        String uri = request.getDecodedRequestURI();
        if (uri == null || uri.contains("..")) {
            return null;
        }
        String cp = request.getContextPath();
        if (cp != null && !cp.isEmpty()) {
            // the prefix itself, without its slash ("/app"), was never served (Grizzly mapped it to an empty path): 404 as
            // before, unless the mount opted into redirectBarePrefix() (Δ240b), which answers before this
            if (uri.equals(cp) || !uri.startsWith(cp)) {
                return null;
            }
            uri = uri.substring(cp.length());
        }
        return uri;
    }

    protected boolean handle(final String uri,
            final GatfRequest request,
            final GatfResponse response) throws Exception {

        boolean found = false;

        final File[] fileFolders = docRoots.toArray(new File[0]);

        File resource = null;

        for (int i = 0; i < fileFolders.length; i++) {
            final File webDir = fileFolders[i];
            // local file
            resource = new File(webDir, uri);
            final boolean exists = resource.exists();
            final boolean isDirectory = resource.isDirectory();

            if (exists && isDirectory) {
                final File f = new File(resource, "/index.html");
                if (f.exists()) {
                    resource = f;
                    found = true;
                    break;
                }
            }

            if (isDirectory || !exists) {
                found = false;
            } else {
                found = true;
                break;
            }
        }

        if (!found) {
            LOGGER.trace("File not found {0}", resource);
            return false;
        }

        assert resource != null;
        
        // Δ217's Upgrade + Connection: close rule now holds for every route, in the server adapter (Δ220): h2c is
        // performed there, and any other Upgrade it did not perform is answered with Connection: close
        
        // If it's not HTTP GET - return method is not supported status
        if (!Method.GET.equals(request.getMethod())) {
            LOGGER.trace("File found {0}, but HTTP method {1} is not allowed",
                    new Object[] {resource, request.getMethod()});
            response.setStatus(HttpStatus.METHOD_NOT_ALLOWED_405);
            response.setHeader("Allow", "GET");
            return true;
        }
        
        pickupContentType(response, resource.getPath());
        
        if(isAuthMode && resource.getAbsolutePath().endsWith("index.html")) {
        	// Δ204: the rewritten page is sent from memory. It used to be written to a new indx__*.html temp file per
        	// request that was never deleted, so a long-running server filled the temp dir
        	byte[] body = authIndexBytes(resource);
        	response.setContentLength(body.length);
        	response.getOutputStream().write(body);
        	return true;
        }
        
        sendFile(response, resource);

        return true;
    }

    /** As Grizzly's {@code StaticHttpHandlerBase.pickupContentType}: by extension, unless the handler set one. */
    static void pickupContentType(GatfResponse response, String path) {
        if (response.getHeader("Content-Type") == null) {
            response.setContentType(MimeTypes.forPath(path));
        }
    }

    /** 200, the Content-Type and length, then the file streamed (large reports and trace.zip are not held in memory). */
    static void sendFile(GatfResponse response, File file) throws java.io.IOException {
        response.setStatus(HttpStatus.OK_200);
        pickupContentType(response, file.getPath());
        response.setContentLengthLong(file.length());
        try (InputStream in = new FileInputStream(file)) {
            in.transferTo(response.getOutputStream());
        }
    }

    static String authIndexHtml(String filecontents) {
    	filecontents = filecontents.replace("id=\"loginform\" class=\"log-form hidden\"", "id=\"loginform\" class=\"log-form\"");
    	filecontents = filecontents.replace("id=\"toptoolbar\" class=\"", "id=\"toptoolbar\" class=\"hidden ");
    	filecontents = filecontents.replace("id=\"subnav\" class=\"", " id=\"subnav\" class=\"hidden ");
    	filecontents = filecontents.replace("id=\"myModal\" class=\"", "id=\"myModal\" class=\"hidden ");
    	filecontents = filecontents.replace(" id=\"main\" class=\"\"", " id=\"main\" class=\"hidden\"");
    	return filecontents;
    }

    static byte[] authIndexBytes(File src) throws java.io.IOException {
    	return authIndexHtml(FileUtils.readFileToString(src, "UTF-8")).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
