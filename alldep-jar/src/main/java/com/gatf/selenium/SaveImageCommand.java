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
import com.gatf.selenium.FindCommandImpl;   // nested supertype: resolved in file scope, not via inheritance

/** Δ182 — promoted verbatim from the nested Command.SaveImageCommand (capture family; inherits the same members/nested types). */
public class SaveImageCommand extends FindCommandImpl {
        String fpath;
        boolean isTmp = false;
        SaveImageCommand(String val, Object[] cmdDetails, CommandState state, boolean isTmp) {
            super(cmdDetails, state);
            String[] parts = val.split("[\t ]+");
            if(parts.length==1) {
                fpath = System.nanoTime()+".png";
                cond = new FindCommand(parts[0].trim(), fileLineDetails, state);
            } else {
            	cond = new FindCommand(parts[0].trim(), fileLineDetails, state);
                fpath = unSantizedUnQuoted(parts[1].trim(), state);
            }
            this.isTmp = isTmp;
        }
        String toCmd() {
            return "imgsave \"" + fpath + "\"";
        }
        String javacode() {
            String filepath = "evaluate(\""+esc(fpath)+"\")";
            if(isTmp) {
            	filepath = "getOutDir() + java.io.File.separator + evaluate(\"" + esc(fpath) + "\")";
            }
            StringBuilder b = new StringBuilder();
            b.append(cond.javacodeonly());
            b.append("saveImageToFile(get___d___(), ___ce___.get(0), "+filepath+");\n");
            return b.toString();
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Save element image to file",
				"\timgsave {element-selector} {optional image-file-path-to-save-screenshot-to}",
				"Examples :-",
	    		"\timgsave id@'eleid'",
	    		"\timgsave id@'eleid' '/path/to/image/file/file.png'",
	    		"\timgsave image@'logo.png' '/path/to/image/file/logo-on-screen.png'"
            };
        }
    /** Δ207: parse factory for `imgsave` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new SaveImageCommand(cmd.substring(8).trim(), cmdDetails, state, false);
    }
}
