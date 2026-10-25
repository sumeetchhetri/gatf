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
package com.gatf.ui.http;

import java.util.HashMap;
import java.util.Map;

/**
 * Δ220: the file-extension to Content-Type table the console's static files were always served with (the classic
 * servlet-container table Grizzly 2.4 shipped): an unknown extension is {@code text/plain}, a name without one
 * {@code text/html}. Kept as it was so {@code /app} and report downloads answer the same Content-Type as before.
 */
public final class MimeTypes {

    private static final Map<String, String> TYPES = new HashMap<String, String>();

    static {
        String[] t = {
            "abs", "audio/x-mpeg", "ai", "application/postscript", "aif", "audio/x-aiff", "aifc", "audio/x-aiff", "aiff",
            "audio/x-aiff", "aim", "application/x-aim", "art", "image/x-jg", "asf", "video/x-ms-asf", "asx",
            "video/x-ms-asf", "au", "audio/basic", "avi", "video/x-msvideo", "avx", "video/x-rad-screenplay", "bcpio",
            "application/x-bcpio", "bin", "application/octet-stream", "bmp", "image/bmp", "body", "text/html", "cdf",
            "application/x-cdf", "cer", "application/x-x509-ca-cert", "class", "application/java", "cpio",
            "application/x-cpio", "csh", "application/x-csh", "css", "text/css", "dib", "image/bmp", "doc",
            "application/msword", "dtd", "application/xml-dtd", "dv", "video/x-dv", "dvi", "application/x-dvi", "eps",
            "application/postscript", "etx", "text/x-setext", "exe", "application/octet-stream", "gif", "image/gif",
            "gk", "application/octet-stream", "gtar", "application/x-gtar", "gz", "application/x-gzip", "hdf",
            "application/x-hdf", "hqx", "application/mac-binhex40", "htc", "text/x-component", "htm", "text/html",
            "html", "text/html", "hqx", "application/mac-binhex40", "ief", "image/ief", "jad",
            "text/vnd.sun.j2me.app-descriptor", "jar", "application/java-archive", "java", "text/plain", "jnlp",
            "application/x-java-jnlp-file", "jpe", "image/jpeg", "jpeg", "image/jpeg", "jpg", "image/jpeg", "js",
            "text/javascript", "kar", "audio/x-midi", "latex", "application/x-latex", "m3u", "audio/x-mpegurl", "mac",
            "image/x-macpaint", "man", "application/x-troff-man", "mathml", "application/mathml+xml", "me",
            "application/x-troff-me", "mid", "audio/x-midi", "midi", "audio/x-midi", "mif", "application/x-mif", "mov",
            "video/quicktime", "movie", "video/x-sgi-movie", "mp1", "audio/x-mpeg", "mp2", "audio/x-mpeg", "mp3",
            "audio/x-mpeg", "mpa", "audio/x-mpeg", "mpe", "video/mpeg", "mpeg", "video/mpeg", "mpega", "audio/x-mpeg",
            "mpg", "video/mpeg", "mpv2", "video/mpeg2", "ms", "application/x-wais-source", "nc", "application/x-netcdf",
            "oda", "application/oda", "ogg", "application/ogg", "pbm", "image/x-portable-bitmap", "pct", "image/pict",
            "pdf", "application/pdf", "pgm", "image/x-portable-graymap", "pic", "image/pict", "pict", "image/pict",
            "pls", "audio/x-scpls", "png", "image/png", "pnm", "image/x-portable-anymap", "pnt", "image/x-macpaint",
            "ppm", "image/x-portable-pixmap", "ppt", "application/powerpoint", "ps", "application/postscript", "psd",
            "image/x-photoshop", "qt", "video/quicktime", "qti", "image/x-quicktime", "qtif", "image/x-quicktime", "ras",
            "image/x-cmu-raster", "rdf", "application/rdf+xml", "rgb", "image/x-rgb", "rm",
            "application/vnd.rn-realmedia", "roff", "application/x-troff", "rtf", "application/rtf", "rtx",
            "text/richtext", "sh", "application/x-sh", "shar", "application/x-shar", "shtml",
            "text/x-server-parsed-html", "sit", "application/x-stuffit", "smf", "audio/x-midi", "snd", "audio/basic",
            "src", "application/x-wais-source", "sv4cpio", "application/x-sv4cpio", "sv4crc", "application/x-sv4crc",
            "svg", "image/svg+xml", "svgz", "image/svg+xml", "swf", "application/x-shockwave-flash", "t",
            "application/x-troff", "tar", "application/x-tar", "tcl", "application/x-tcl", "tex", "application/x-tex",
            "texi", "application/x-texinfo", "texinfo", "application/x-texinfo", "tif", "image/tiff", "tiff",
            "image/tiff", "tr", "application/x-troff", "tsv", "text/tab-separated-values", "txt", "text/plain", "ulw",
            "audio/basic", "ustar", "application/x-ustar", "xbm", "image/x-xbitmap", "xml", "application/xml", "xpm",
            "image/x-xpixmap", "xsl", "application/xml", "xslt", "application/xslt+xml", "xwd", "image/x-xwindowdump",
            "vsd", "application/x-visio", "vxml", "application/voicexml+xml", "wav", "audio/x-wav", "wbmp",
            "image/vnd.wap.wbmp", "wml", "text/vnd.wap.wml", "wmlc", "application/vnd.wap.wmlc", "wmls",
            "text/vnd.wap.wmls", "wmlscriptc", "application/vnd.wap.wmlscriptc", "wrl", "x-world/x-vrml", "xht",
            "application/xhtml+xml", "xhtml", "application/xhtml+xml", "xls", "application/vnd.ms-excel", "xul",
            "application/vnd.mozilla.xul+xml", "Z", "application/x-compress", "z", "application/x-compress", "zip",
            "application/zip",
        };
        for (int i = 0; i + 1 < t.length; i += 2) TYPES.put(t[i], t[i + 1]);
    }

    private MimeTypes() {
    }

    /** The Content-Type for a file path, by its last extension (case-sensitive, as before). */
    public static String forPath(String path) {
        int dot = path.lastIndexOf('.');
        if (dot <= 0) return "text/html";
        String ct = TYPES.get(path.substring(dot + 1));
        return ct == null ? "text/plain" : ct;
    }
}
