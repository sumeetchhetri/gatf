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

/** Δ182 — promoted verbatim from the nested Command.ConfirmCommand (dialogs family; inherits the same members/nested types). */
public class ConfirmCommand extends Command {
        String value;
        boolean isOk = true;
        String toCmd() {
            return "";
        }
        String javacode() {
            if(value!=null && !value.isEmpty()) {
            	return "\nGatfAssert.assertTrue(\"\", handleAlertConfirm(___cw___, true, "+isOk+", \""+esc(value)+"\"));\n";
                /*String avn = state.alvarname();
                String c = "Alert "+avn+" = ___cw___.switchTo().alert();\n";
                c += "\nAssert.assertEquals(\""+esc(value)+"\", "+avn+".getText());\n"+avn+"."+(isOk?"accept":"dismiss")+"();\n";
                return c;*/
            } else {
            	return "\nGatfAssert.assertTrue(\"\", handleAlertConfirm(___cw___, true, "+isOk+", null));\n";
                //return "___cw___.switchTo().alert()."+(isOk?"accept":"dismiss")+"();";
            }
        }
        public ConfirmCommand(String info, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] t = info.equals("")?new String[] {"ok"}:info.trim().split("[\t ]+");
            if(t[0].trim().isEmpty()) {
                t[0] = "ok";
            }
            if(!t[0].toLowerCase().trim().matches("ok|cancel|yes|no|true|false|1|0")) {
                throwParseError(null, new RuntimeException("confirm dialog can be accepted or dismissed, one of (ok|cancel|yes|no) allowed"));
            }
            if(t[0].toLowerCase().trim().matches("cancel|no|false|0")) {
                isOk = false;
            }
            if(t.length>1)
            {
                value = unSantizedUnQuoted(t[1], state);
            }
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Handle Confirm Dialog",
        		"\tconfirm ok|cancel|yes|no {optional button-text-to-check}",
        		"Examples :-",
        		"\tconfirm ok",
        		"\tconfirm yes",
        		"\tconfirm cancel",
        		"\tconfirm no",
        		"\tconfirm yes 'Confirm'",
            };
        }
    /** Δ207: parse factory for `confirm` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new ConfirmCommand(cmd.substring(8).trim(), cmdDetails, state);
    }
    /** Δ207: parse factory for `confirm` with no argument (moved from the Command.parse dispatch). */
    static Command parseBare(String cmd, Object[] cmdDetails, CommandState state) {
        return new ConfirmCommand("", cmdDetails, state);
    }
}
