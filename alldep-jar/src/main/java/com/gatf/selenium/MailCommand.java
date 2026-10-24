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

/** Δ182 — promoted verbatim from the nested Command.MailCommand (messaging + network family; inherits the same members/nested types). */
public class MailCommand extends Command {
    	String from, to, subject, content;
    	long timeout = 20000;
        MailCommand(String cmd, Object[] cmdDetails, CommandState state) {
            super(cmdDetails, state);
            String[] parts = cmd.trim().split("[\t ]+");
            if(parts.length<=0 || StringUtils.isBlank(parts[0])) {
            	throwParseError(null, new RuntimeException("Mail Simulator Message Checker command needs test name argument"));
            }
            name = unSantizedUnQuoted(parts[0].trim(), state);
            if(parts.length<=1 || StringUtils.isBlank(parts[1])) {
            	throwParseError(null, new RuntimeException("Mail Simulator Message Checker command needs from address argument"));
            }
            from = unSantizedUnQuoted(parts[1].trim(), state);
            if(parts.length<=2 || StringUtils.isBlank(parts[2])) {
            	throwParseError(null, new RuntimeException("Mail Simulator Message Checker command needs to address argument"));
            }
            to = unSantizedUnQuoted(parts[2].trim(), state);
            if(parts.length<=3 || StringUtils.isBlank(parts[3])) {
            	throwParseError(null, new RuntimeException("Mail Simulator Message Checker command needs subject argument"));
            }
            subject = unSantizedUnQuoted(parts[3].trim(), state);
            if(parts.length>4 && StringUtils.isNotBlank(parts[4])) {
	            try {
					timeout = Long.parseLong(parts[4].trim());
				} catch (Exception e) {
					content = unSantizedUnQuoted(parts[4].trim(), state);
				}
            }
            if(parts.length>5 && StringUtils.isNotBlank(parts[5])) {
	            try {
					timeout = Long.parseLong(parts[5].trim());
				} catch (Exception e) {
					throwParseError(null, new RuntimeException("Mail Simulator Message Checker command timeout argument should be a number"));
				}
            }
            if(content==null) content = "";
        }
        String toCmd() {
            return "mail \"" + name + "\" \""+from+"\" \""+to+"\" \""+subject+"\" \""+content+"\" " + timeout;
        }
        String javacode() {
            return "checkMail(\""+esc(name)+"\", \""+esc(from)+"\", \""+esc(to)+"\", \""+esc(subject)+"\", \""+esc(content)+"\", "+timeout+");\n";
        }
        public static String[] toSampleSelCmd() {
        	return new String[] {
        		"Check whether email was received from a given sender, for a given receiver, with a given subject and matching the given content with timeout period",
        		"\tmail {name}  {from} {to} {subject} {content}? {timeout}?",
        		"Examples :-",
        		"\tmail 'mail for appointment' 'abc@a.com' 'abc@b.com' 'Hello There'",
        		"\tmail 'mail for appointment' 'abc@a.com' 'abc@b.com' 'Hello There' 'How are you doing today'",
        		"\tmail 'mail for appointment' 'abc@a.com' 'abc@b.com' 'Hello There' 'How are you doing today (.*)'",
        		"\tmail 'mail for appointment' 'abc@a.com' 'abc@b.com' 'Hello There' 'How are you doing today (.*)' 50000",
            };
        }
    /** Δ207: parse factory for `mail` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new MailCommand(cmd.substring(5).trim(), cmdDetails, state);
    }
}
