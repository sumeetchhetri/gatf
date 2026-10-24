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
package com.gatf.selenium;

import java.io.File;

/** Δ182 — promoted verbatim from the nested Command.ScreenshotCommand (capture family; inherits the same members/nested types). */
public class ScreenshotCommand extends Command {
        String fpath;
        boolean isTmp = false;
        ScreenshotCommand(String code, Object[] cmdDetails, CommandState state, boolean isTmp) {
            super(cmdDetails, state);
            code = unSantizedUnQuoted(code, state);
            this.fpath = code.trim().isEmpty()?System.nanoTime()+".png":code;
            this.isTmp = isTmp;
        }
        String toCmd() {
            return "screenshot \"" + fpath + "\"";
        }
        String javacode() {
            String filepath = "evaluate(\""+esc(fpath)+"\")";
            if(isTmp) {
            	filepath = "getOutDir() + java.io.File.separator + evaluate(\"" + esc(fpath) + "\")";
            }
            return "screenshotAsFile(get___d___(), "+filepath+");\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Take screenshot",
				"\tscreenshot {image-file-path-to-save-screenshot-to}",
				"Examples :-",
	    		"\tscreenshot",
	    		"\tscreenshot \"/path/to/image/file/file.png\""
            };
        }
    /** Δ207: parse factory for `screenshot` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new ScreenshotCommand(cmd.substring(10).trim(), cmdDetails, state, false);
    }
}
