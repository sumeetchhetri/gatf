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

import com.gatf.selenium.FindCommandImpl;   // nested supertype: resolved in file scope, not via inheritance

/** Δ182 — promoted verbatim from the nested Command.ReadImageTextCommand (capture family; inherits the same members/nested types). */
public class ReadImageTextCommand extends FindCommandImpl {
        String varname, fpath;
        ReadImageTextCommand(String val, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = val.split("[\t ]+");
            cond = new FindCommand(parts[0].trim(), fileLineDetails, state);
            if(parts.length<2)
            	throwParseError(cmdDetails, new RuntimeException("variable name should be provided.."));
            
            varname = unSantizedUnQuoted(parts[1].trim(), state);
            fpath = System.nanoTime()+".png";
            if(parts.length>2) {
                fpath = unSantizedUnQuoted(parts[2].trim(), state);
            }
        }
        String toCmd() {
            return "readimgtext " + varname + " \"" + fpath + "\"";
        }
        String javacode() {
            String filepath = "evaluate(\""+esc(fpath)+"\")";
            StringBuilder b = new StringBuilder();
            b.append(cond.javacodeonly());
            String cd = varname.startsWith("@")?"\n___cxt___add_param__(\""+varname.substring(1)+"\", readImageText(get___d___(), ___ce___.get(0), "+filepath+"));":"\n___add_var__(\""+varname+"\", readImageText(get___d___(), ___ce___.get(0), "+filepath+"));\n";
            b.append(cd);
            return b.toString();
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
				"Read text from an element image using OCR (Captcha)",
				"\treadimgtext {element-selector} {varname} {optional image-file-path-to-save-screenshot-to}",
				"\tocr {element-selector} {varname} {optional image-file-path-to-save-screenshot-to}",
				"Examples :-",
	    		"\treadimgtext id@'eleid' somevar",
	    		"\tocr id@'eleid' somevar",
	    		"\treadimgtext id@'eleid' captchatext '/path/to/image/file/file.png'",
	    		"\treadimgtext image@'price-box.png' pricetext"
            };
        }
    /** Δ207: parse factory for `readimgtext` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new ReadImageTextCommand(cmd.substring(12).trim(), cmdDetails, state);
    }
    /** Δ207: parse factory for `ocr` (moved from the Command.parse dispatch). */
    static Command parseOcr(String cmd, Object[] cmdDetails, CommandState state) {
        return new ReadImageTextCommand(cmd.substring(4).trim(), cmdDetails, state);
    }
}
