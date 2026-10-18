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

import org.apache.commons.lang3.StringUtils;

/** Δ182 — promoted verbatim from the nested Command.PrintPDFCommand (capture family; inherits the same members/nested types). */
public class PrintPDFCommand extends Command {
        boolean extractText = false;
        String colsep = "|";
        PrintPDFCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = cmd.trim().split("[\t ]+");
            this.extractText = parts.length>1 && parts[1].trim().equalsIgnoreCase("text")?true:false;
            // the separator is the 3rd token (`printpdf <file> text <sep>`); this used to read parts[1], i.e. the word "text"
            colsep = (parts.length>2 && StringUtils.isNotBlank(parts[2]))?unSantizedUnQuoted(parts[2].trim(), state):"|";
            name = unSantizedUnQuoted(parts[0].trim(), state);
            if(StringUtils.isBlank(name)) {
            	throwParseError(null, new RuntimeException("Print pdf command needs a file path argument"));
            }
        }
        String toCmd() {
            return "printpdf \"" + name + "\"" + (extractText?" text" + ("|".equals(colsep)?"":" " + colsep):"");
        }
        String javacode() {
            return "\nprintToPdf(___cw___, evaluate(\""+esc(name)+"\"), "+extractText+", \""+esc(colsep)+"\");\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Print the page to a PDF file (optionally extract its text/tables to <file>.txt)",
        		"\tprintpdf {pdf-filepath} {text?} {col-separator}?",
        		"Examples :-",
        		"\tprintpdf '/path/to/page.pdf'",
        		"\tprintpdf '/path/to/page.pdf' text",
        		"\tprintpdf '/path/to/page.pdf' text ;",
            };
        }
    /** Δ207: parse factory for `printpdf` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new PrintPDFCommand(cmd.substring(9).trim(), cmdDetails, state);
    }
}
